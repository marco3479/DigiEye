package com.digieye.accessibility

import android.app.Activity
import android.app.AlertDialog
import android.content.*
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.database.Cursor
import android.util.AtomicFile
import org.json.JSONObject
import okio.ByteString.Companion.encodeUtf8
import java.io.*
import java.security.MessageDigest
import java.util.zip.*

private const val pilot = "com.digieye"
private const val family = "com.digieye.family"
private val transferUri = Uri.parse("content://com.digieye.familytransfer/workspace")
private val folders = setOf("voice-memos","memo-transcripts","digieye-home")

internal fun beginPlayTransfer(activity: Activity) {
    require(activity.packageName == pilot)
    val pm = activity.packageManager
    val signature = runCatching { activity.assets.open("transfer-cert.sha256").bufferedReader().use { it.readText().trim() } }.getOrNull()
    require(signature?.matches(Regex("[a-fA-F0-9]{64}")) == true) { "Install the pilot update paired to your Google Play signing certificate first." }
    val fingerprint = signature!!.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
    require(pm.hasSigningCertificate(family,fingerprint,PackageManager.CERT_INPUT_SHA256)) { "Install the DigiEye internal test from Google Play first." }
    activity.startActivity(Intent(Intent.ACTION_VIEW,transferUri).setClassName(family,PlayImportActivity::class.java.name)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
}

// Android grants access to this non-exported provider only to the explicit
// signed recipient. The workspace streams locally with no shared-storage copy.
class PlayTransferProvider : ContentProvider() {
    override fun onCreate() = true
    override fun getType(uri: Uri) = "application/zip"
    override fun query(uri: Uri,p:Array<out String>?,s:String?,a:Array<out String>?,o:String?):Cursor? = null
    override fun insert(uri: Uri,v:ContentValues?):Uri? = null
    override fun update(uri:Uri,v:ContentValues?,s:String?,a:Array<out String>?) = 0
    override fun delete(uri:Uri,s:String?,a:Array<out String>?) = 0
    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        require(callingPackage==family && uri==transferUri && mode=="r")
        val context=requireNotNull(context)
        val pipe=ParcelFileDescriptor.createReliablePipe()
        Thread {
            try {
                // Leave the reliable descriptor open until success or closeWithError.
                val output=FileOutputStream(pipe[1].fileDescriptor)
                val zip=ZipOutputStream(BufferedOutputStream(output))
                fun bytes(name:String,data:ByteArray) {zip.putNextEntry(ZipEntry(name));zip.write(data);zip.closeEntry()}
                val raw=File(context.filesDir,"live-device").readText().trim()
                require(raw.matches(Regex("[0-9a-f]{64}")))
                bytes("cloud-device","digieye-vercel-voice-v1".encodeUtf8().hmacSha256(raw.encodeUtf8()).hex().toByteArray())
                val prefs=JSONObject()
                context.getSharedPreferences("live_workspace",Context.MODE_PRIVATE).all.forEach { (k,v) ->
                    if(k!="wakeWanted" && (v is String || v is Boolean || v is Number)) prefs.put(k,v)
                }
                bytes("settings.json",prefs.toString().toByteArray())
                PersonalMemory(context).use { memory ->
                    val entries=org.json.JSONArray()
                    memory.readableDatabase.rawQuery("SELECT topic,label,detail,updated FROM memories",null).use { c ->
                        while(c.moveToNext()) entries.put(JSONObject().put("topic",c.getString(0)).put("label",c.getString(1)).put("detail",c.getString(2)).put("updated",c.getLong(3)))
                    }
                    bytes("memories.json",entries.toString().toByteArray())
                }
                for (folder in folders) {
                    val root=File(context.filesDir,folder)
                    for(file in root.walkTopDown().filter { it.isFile }) {
                        require(file.canonicalPath.startsWith(root.canonicalPath+File.separator))
                        zip.putNextEntry(ZipEntry(file.relativeTo(context.filesDir).invariantSeparatorsPath).apply { time=file.lastModified() })
                        file.inputStream().use {it.copyTo(zip)};zip.closeEntry()
                    }
                }
                bytes("complete",byteArrayOf(1))
                zip.finish();zip.flush();pipe[1].close()
            } catch(e:Exception) {runCatching {pipe[1].closeWithError("Transfer interrupted")}}
        }.start()
        return pipe[0]
    }
}

class PlayImportActivity : Activity() {
    override fun onCreate(saved: Bundle?) {
        super.onCreate(saved)
        if(packageName!=family || intent.data!=transferUri || File(filesDir,"cloud-device").exists()) {finish();return}
        AlertDialog.Builder(this).setTitle("Move your DigiEye setup to this app?")
            .setMessage("Copy the pairing, notes, files, memories and recordings from this phone. Android permissions are granted separately.")
            .setNegativeButton("Cancel"){_,_->finish()}.setOnCancelListener{finish()}
            .setPositiveButton("Copy setup"){_,_->Thread { transfer() }.start()}.show()
    }
    private fun transfer() {
        val stage=File.createTempFile("import-",".tmp",cacheDir)
        var result="Transfer interrupted. Your original DigiEye app still has your files."
        try {
            require(stage.delete() && stage.mkdir())
            val input=requireNotNull(contentResolver.openInputStream(transferUri))
            ZipInputStream(BufferedInputStream(input)).use {zip->
                while(true) {
                    val entry=zip.nextEntry ?: break
                    val name=entry.name
                    require(name in setOf("cloud-device","settings.json","memories.json","complete") || name.substringBefore('/') in folders)
                    val target=File(stage,name)
                    require(target.canonicalPath.startsWith(stage.canonicalPath+File.separator) && !target.exists())
                    target.parentFile?.mkdirs()
                    target.outputStream().use {zip.copyTo(it)}
                    if(entry.time>0) target.setLastModified(entry.time)
                }
            }
            require(File(stage,"complete").readBytes().contentEquals(byteArrayOf(1)))
            val device=File(stage,"cloud-device")
            require(device.readText().matches(Regex("[0-9a-f]{64}")))
            for(folder in folders) {
                val root=File(stage,folder)
                for(f in root.walkTopDown().filter {it.isFile}) {
                    val dest=File(filesDir,f.relativeTo(stage).path);dest.parentFile?.mkdirs()
                    if(dest.exists()) {
                        require(dest.length()==f.length() && digest(dest).contentEquals(digest(f))) { "Existing file differs." }
                    } else require(f.renameTo(dest))
                }
            }
            PersonalMemory(this).use { memory->
                val db=memory.writableDatabase
                val entries=org.json.JSONArray(File(stage,"memories.json").readText())
                db.beginTransaction()
                try {
                    for(i in 0 until entries.length()) {val m=entries.getJSONObject(i)
                        db.execSQL("INSERT OR IGNORE INTO memories(topic,label,detail,updated) VALUES(?,?,?,?)",arrayOf(m.getString("topic"),m.getString("label"),m.getString("detail"),m.getLong("updated")))
                    }
                    db.setTransactionSuccessful()
                } finally {db.endTransaction()}
            }
            val prefs=JSONObject(File(stage,"settings.json").readText())
            val edit=getSharedPreferences("live_workspace",MODE_PRIVATE).edit()
            for(k in prefs.keys()) when(val v=prefs.get(k)) {
                is String->edit.putString(k,v);is Boolean->edit.putBoolean(k,v);is Int->edit.putInt(k,v)
                is Long->edit.putLong(k,v);is Double->edit.putFloat(k,v.toFloat())
            }
            check(edit.commit())
            check(device.renameTo(File(filesDir,"cloud-device")))
            result="Setup copied. Turn off hands-free in the original app, then enable hands-free and the Android permissions in the Play app."
        } catch(_:Exception) { } finally {stage.deleteRecursively()}
        runOnUiThread {if(!isFinishing && !isDestroyed) AlertDialog.Builder(this).setMessage(result)
            .setPositiveButton("Done"){_,_->finish()}.setOnCancelListener{finish()}.show()}
    }
    private fun digest(file:File):ByteArray {
        val sum=MessageDigest.getInstance("SHA-256")
        java.security.DigestInputStream(file.inputStream(),sum).use {it.copyTo(object:OutputStream(){override fun write(b:Int){};override fun write(b:ByteArray,off:Int,len:Int){}})}
        return sum.digest()
    }
}
