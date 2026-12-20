'use strict'
window.terrainStatus=(()=>{
  const notice=document.getElementById('notice')
  const retry=document.getElementById('retry')
  const status=document.getElementById('statusText')
  const bar=document.getElementById('progress')
  const timer=setTimeout(unavailable,12000)
  retry.onclick=()=>location.reload()
  function progress(completed,message,total=bar.max){
    if(document.body.dataset.phase!=='loading'||completed<=bar.value)return
    bar.max=total
    bar.value=completed
    status.textContent=message
  }
  function unavailable(){
    clearTimeout(timer)
    window.ready=false
    document.body.dataset.phase='static'
    retry.hidden=false
    notice.hidden=false
  }
  function live(){
    if(document.body.dataset.phase!=='loading')return
    clearTimeout(timer)
    bar.value=bar.max
    window.ready=true
    document.body.dataset.phase='live'
    notice.hidden=true
    retry.hidden=true
  }
  function failDuringStartup(){
    if(!window.ready)unavailable()
  }
  addEventListener('error',failDuringStartup)
  addEventListener('unhandledrejection',failDuringStartup)
  document.addEventListener('securitypolicyviolation',event=>{
    if(event.effectiveDirective==='worker-src')unavailable()
  })
  return {progress,unavailable,live}
})()
