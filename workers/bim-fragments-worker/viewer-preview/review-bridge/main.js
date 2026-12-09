import {installViewerReviewBridge,VIEWER_REVIEW_BRIDGE_PROTOCOL} from '../../../../packages/bim-viewer-runtime/src/viewer-review-bridge.mjs';
import {createCollaborationViewerReviewAuth} from '../../../../packages/bim-viewer-runtime/src/viewer-review-bridge-auth.mjs';
import {validateViewerReviewProfile} from '../../../../packages/bim-viewer-runtime/src/viewer-review-profile.mjs';
import {postViewerReviewAccountStatus} from './account-status-messages.mjs';
import './style.css';
const form=document.querySelector('#bridge-login'),message=document.querySelector('#bridge-status'),account=document.querySelector('#bridge-account'),password=document.querySelector('#bridge-password'),button=form.querySelector('button'),guest=document.querySelector('#bridge-guest'),logout=document.querySelector('#bridge-logout'),logoutDialog=document.querySelector('#bridge-logout-dialog'),logoutCancel=document.querySelector('#bridge-logout-cancel'),logoutConfirm=document.querySelector('#bridge-logout-confirm');
const profileCard=document.querySelector('#bridge-profile'),profileName=document.querySelector('#bridge-profile-name'),profileLogin=document.querySelector('#bridge-profile-login'),profileStatus=document.querySelector('#bridge-profile-status'),profileInitial=document.querySelector('#bridge-avatar-initial'),defaultAvatar=profileInitial.querySelector('svg');
let port=null,verified=false,busy=false,checkJob=null,lastSentState=null;
function renderProfile(state){
 if(state.status!=='authenticated'){profileCard.hidden=true;profileName.textContent='';profileLogin.textContent='';profileStatus.textContent='';profileInitial.replaceChildren(defaultAvatar);return;}
 let profile=null;try{if(state.profile)profile=validateViewerReviewProfile(state.profile);}catch{/* Profile metadata never controls authorization. */}
 const title=profile?.displayName||profile?.username;profileCard.hidden=false;profileName.textContent=title||'已登录';profileLogin.hidden=!profile?.username||profile.username===title;profileLogin.textContent=profile?.username?`账号：${profile.username}`:'';
 const initial=title?Array.from(title)[0]:null;if(initial)profileInitial.textContent=initial.toLocaleUpperCase();else profileInitial.replaceChildren(defaultAvatar);
 const status=auth.getProfileStatus();profileStatus.hidden=status!=='loading'&&status!=='unavailable';profileStatus.textContent=status==='loading'?'正在读取账号资料…':status==='unavailable'?'账号资料暂不可用':'';
}
function sendStatus(state){
 if(!verified||state===lastSentState)return;
 postViewerReviewAccountStatus(port,state);lastSentState=state;
}
function render(state){
 renderProfile(state);button.disabled=busy;guest.hidden=state.status!=='guest';guest.disabled=busy;logout.hidden=state.status!=='authenticated';logout.disabled=busy;
 form.hidden=state.status==='authenticated'||state.status==='checking';if(state.status!=='authenticated'&&logoutDialog.open)logoutDialog.close();
 message.textContent=state.status==='authenticated'?(state.projectAccess==='denied'?'当前账号没有此项目或模型的访问权限':state.projectAccess==='allowed'?'':'正在检查项目权限…'):state.status==='checking'?'正在验证登录状态…':state.status==='unavailable'?'登录服务暂不可用，请稍后重试':auth.getSessionExpired()?'登录已过期，请重新登录':'';
 if(verified)sendStatus(state);
}
const auth=createCollaborationViewerReviewAuth({projectId:'844',onStateChange:render,onProfileStatusChange(){if(verified)renderProfile(auth.getState());},onNeedsLogin(){if(verified)render(auth.getState());},onAuthenticated(){password.value='';port?.postMessage({protocol:VIEWER_REVIEW_BRIDGE_PROTOCOL,type:'authenticated'});}});
async function check(){if(checkJob)return checkJob;busy=true;render(auth.getState());checkJob=auth.bootstrap().catch(()=>{message.textContent='检查已取消，请重新打开账号面板';}).finally(()=>{busy=false;checkJob=null;render(auth.getState());});return checkJob;}
const receive=event=>{const value=event.data;if(!verified||!value||typeof value!=='object'||Object.keys(value).length!==3||value.protocol!==VIEWER_REVIEW_BRIDGE_PROTOCOL||value.type!=='account-command'||value.command!=='check'||busy)return;void check();};
const bridge=installViewerReviewBridge({parentOrigin:'https://viewer-preview.zhuoyusmart.top',projectId:'844',getStore:options=>auth.getStore(options),onConnected(value){port=value.port;verified=true;port.addEventListener('message',receive);sendStatus(auth.getState());void check();}});
form.addEventListener('submit',async event=>{
 event.preventDefault();if(!verified||busy)return;
 const input={loginName:account.value,password:password.value};busy=true;render(auth.getState());
 let failureMessage='';
 try{if(await auth.login(input))port?.postMessage({protocol:VIEWER_REVIEW_BRIDGE_PROTOCOL,type:'account-login-complete'});}
 catch(error){failureMessage=auth.getState().status==='authenticated'?'账号已登录，但尚未获得当前项目权限':error?.status===401?'账号或密码不正确，请重试':'登录暂未完成，请稍后重试';}
 finally{password.value='';busy=false;render(auth.getState());if(failureMessage)message.textContent=failureMessage;}
});
guest.addEventListener('click',()=>{if(!verified||busy||auth.getState().status!=='guest')return;password.value='';port.postMessage({protocol:VIEWER_REVIEW_BRIDGE_PROTOCOL,type:'account-guest'});});
logout.addEventListener('click',()=>{if(!verified||busy||auth.getState().status!=='authenticated')return;logoutDialog.showModal();});
logoutCancel.addEventListener('click',()=>logoutDialog.close());
logoutConfirm.addEventListener('click',async()=>{logoutDialog.close();if(!verified||busy||auth.getState().status!=='authenticated')return;busy=true;render(auth.getState());let failure=false;try{await auth.logout();}catch{failure=true;}finally{password.value='';busy=false;render(auth.getState());if(failure)message.textContent='退出登录未完成，请重新打开账号面板核对。';}});
window.addEventListener('pagehide',event=>{if(!event.persisted){port?.removeEventListener('message',receive);bridge.dispose();auth.dispose();renderProfile({status:'unavailable'});}},{once:true});
if(window.parent===window)message.textContent='请从模型页面右上角的账号入口打开。';
