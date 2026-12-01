export function checkedWakeProfile(value) {
  if (value===null) return null;
  if(value?.version!==1 || value.name!=="Moto" || !Number.isFinite(value.threshold) ||
    value.threshold<=0 || value.threshold>.32 || !Array.isArray(value.templates) || value.templates.length!==2 ||
    !value.templates.every(t=>Array.isArray(t) && t.length>=12 && t.length<=110 &&
      t.every(f=>Array.isArray(f) && f.length===12 && f.every(v=>Number.isInteger(v)&&Math.abs(v)<=100))))
    throw Error("Invalid Moto pronunciation profile.");
  // Raw samples and extra client fields never enter the archive.
  return {version:1,name:"Moto",threshold:value.threshold,templates:value.templates};
}
