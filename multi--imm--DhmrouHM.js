import{a as o,b as m}from"./imageSrc--imm--CN1Z2mUu.js";const i=o,d=m,e=i.length,s=document.getElementById("imageContainer"),a=document.getElementById("currentLabel");let t=0;function n(c){s.innerHTML=`
    <div class="outBox">
      <div class="imgSection clear">
        <img src="${i[c]}" />
      </div>
    </div>
    <div class="outBox">
      <div class="imgSection clear">
        <img src="${d[c]}" />
      </div>
    </div>
  `,a.textContent=`${c+1} / ${e}`}n(0);document.getElementById("prevBtn").onclick=()=>{t=(t-1+e)%e,n(t)};document.getElementById("nextBtn").onclick=()=>{t=(t+1)%e,n(t)};document.getElementById("submitBtn").onclick=()=>{n(t=(t+1)%e)};document.addEventListener("customSubmit",()=>{document.getElementById("submitBtn").click()});
