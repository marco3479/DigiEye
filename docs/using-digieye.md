# Using DigiEye

Ask for the result you want and listen to what DigiEye finds, does, or needs you to confirm. After pairing a phone, try a familiar task such as reading the screen, then ask for work that combines steps, such as checking a phone setting and saving what you learn.

## Start and end a conversation

Open **Conversation → Talk to DigiEye**. You can interrupt the greeting with your request. Use **Type a request** for typed input, **End voice session** to stop, or say “Bye Digi.” On the phone, **Setup → Try a spoken lesson** opens practice prompts.

## Hands-free across apps

1. In **Setup**, choose **Phone accessibility settings** and enable the DigiEye service. It lets DigiEye read and operate accessible controls in other apps.
2. Return to DigiEye and choose **Enable Hey Digi across apps**. Grant microphone access and allow notifications for the hands-free controls.
3. Go to Android Home. Say “Hey Digi” or “Hi Digi.” After the cue, try “Open Settings and find the list of apps.”

“Bye Digi” ends the session and leaves the wake listener ready. “Turn off hands-free” stops the listener too. You can also stop it from DigiEye or its Android notification. If Android stops the microphone service, or after a restart, reopen DigiEye and check that hands-free is active. To change the wake name, use **Setup → Assistant name**. The phone checks whether its offline listener recognizes the name.

The **Floating voice controls** and **Accessibility shortcut** settings offer another way to reach voice controls while using other apps. Android availability and permission prompts vary by handset.

## Try a task

| Task | Say |
| --- | --- |
| Read the current screen | “What’s on this screen?” |
| Find a setting | “Find out how long my screen stays on before it times out.” |
| Make and review a note | “Create a note called Saturday ideas. Write ‘bring fresh bread.’” Then ask “Read that note back.” |
| Record a memo | “Record.” Speak after the cue. Say “Stop recording” as a separate instruction. |
| Review a proposed call | “Call Alex.” Listen to the name and number, then approve or cancel. |
| Send a text | “Text Alex that I’ll be ten minutes late.” Confirm the recipient and message after the readback. |
| Change the conversation’s audio route | “Use the earpiece” or “Use speakerphone.” |
| Save a detail for later | “Remember that my writing project is called Silver Orchard.” In another session, ask what the project is called. |
| Organize files in DigiEye Home | “Create a Trips folder in DigiEye Home and move Packing into it.” Review the proposed move when prompted. |
| Use the result of one task in another | “Check which audio output you’re using and save the result in a note called Audio check.” |

Saved memos can be played from the phone’s library. While recording, you can also use **Save recording** in the hands-free notification or press Volume Down three times with DigiEye accessibility enabled. A secured lock screen permits tasks such as public lookup and starting a new memo. Reading older private data may require unlocking. Android and the app being used determine which screen controls and notification actions are available.

## Hosted coding

Ask DigiEye to start a small programming task, such as “Write a Python script that summarizes a sample CSV, then test it with example data.” When the paired backend has access to hosted coding, it hands the task to a coding agent in an isolated sample workspace. The agent can write or edit files there and run tests. Ask “How did the coding task go?” to hear its current status and result, or give a follow-up instruction for the same workspace.

Hosted jobs use the sample workspace. Phone files are handled separately in DigiEye Home, and personal repositories are outside the hosted coding workspace. [Architecture and data flow](architecture.md#multi-step-phone-tasks-and-hosted-coding)

## Using DigiEye with Android accessibility tools

Use the Android controls that match how you like to interact with your phone. [TalkBack](https://support.google.com/accessibility/android/answer/6283677?hl=en) reads focused items as you explore a screen. [Voice Access](https://support.google.com/accessibility/android/answer/6151848?hl=en) lets you open apps, select controls, and edit text with spoken commands. [Switch Access](https://support.google.com/accessibility/android/answer/6122836?hl=en) lets you navigate and select items with switches.

DigiEye can carry out several steps of a supported task from one request. For example, ask “Find out how long my screen stays on before it times out.” DigiEye can open Settings, reach the relevant screen, and read the value aloud. If you need to inspect individual controls or enter text directly, choose the Android tool that works best for that part of the task.

For browser sharing and revocation, see the [admin companion guide](companion.md). For provider connections and what leaves the phone, see [connected accounts](deployment.md#optional-account-connections) and [data flow](architecture.md#data-and-sharing).
