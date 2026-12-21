const {onCall,HttpsError}=require('firebase-functions/v2/https');
const admin=require('firebase-admin');
admin.initializeApp();
const db=admin.firestore();
exports.employeeIdLogin=onCall({cors:true,region:'us-central1',maxInstances:10},async(request)=>{
  const employeeId=String(request.data?.employeeId||'').trim().toLowerCase();
  const password=String(request.data?.password||'');
  const apiKey=String(request.data?.apiKey||'');
  if(!/^[a-z0-9-]{3,40}$/.test(employeeId)||password.length<6||!apiKey){
    throw new HttpsError('invalid-argument','Employee ID অথবা পাসওয়ার্ড সঠিক নয়।');
  }
  const index=await db.collection('employeeLoginIndex').doc(employeeId).get();
  if(!index.exists||index.data().active!==true){
    throw new HttpsError('unauthenticated','Employee ID অথবা পাসওয়ার্ড সঠিক নয়।');
  }
  const record=index.data();
  try{
    const response=await fetch('https://identitytoolkit.googleapis.com/v1/accounts:signInWithPassword?key='+encodeURIComponent(apiKey),{
      method:'POST',headers:{'Content-Type':'application/json'},
      body:JSON.stringify({email:record.email,password,returnSecureToken:true})
    });
    const auth=await response.json();
    if(!response.ok||auth.localId!==record.uid){
      throw new Error('invalid credentials');
    }
    const role=await db.collection('userRoles').doc(record.uid).get();
    if(!role.exists||role.data().role!=='employee'||role.data().active!==true){
      throw new Error('inactive account');
    }
    const token=await admin.auth().createCustomToken(record.uid);
    return {token};
  }catch(error){
    throw new HttpsError('unauthenticated','Employee ID অথবা পাসওয়ার্ড সঠিক নয়।');
  }
});
exports.syncEmployeeProfile=onCall({cors:true,region:'us-central1',maxInstances:10},async(request)=>{
  if(!request.auth) throw new HttpsError('unauthenticated','Please sign in as Admin.');
  const caller=await db.collection('userRoles').doc(request.auth.uid).get();
  if(!caller.exists||caller.data().role!=='admin'||caller.data().active!==true){
    throw new HttpsError('permission-denied','Only an active KM Admin can update employee profiles.');
  }
  const oldName=String(request.data?.oldName||'').trim();
  const newName=String(request.data?.newName||'').trim();
  const route=Number(request.data?.route);
  const target=Number(request.data?.target);
  if(!oldName||!newName||!Number.isInteger(route)||route<1||route>6||!Number.isFinite(target)||target<0){
    throw new HttpsError('invalid-argument','Employee profile details are invalid.');
  }
  const namedProfiles=await db.collection('userRoles').where('name','==',oldName).get();
  const matches={docs:namedProfiles.docs.filter(d=>d.data().role==='employee'),size:namedProfiles.docs.filter(d=>d.data().role==='employee').length,empty:namedProfiles.docs.every(d=>d.data().role!=='employee')};
  if(matches.size!==1){
    throw new HttpsError('failed-precondition',matches.empty
      ? 'No employee login profile matches the existing name. Check userRoles name spelling.'
      : 'More than one employee login profile has this name. Update cancelled for safety.');
  }
  const doc=matches.docs[0];
  if(doc.data().active!==true) throw new HttpsError('failed-precondition','The employee login is inactive.');
  await doc.ref.update({name:newName,route,target,updatedAt:admin.firestore.FieldValue.serverTimestamp()});
  return {updated:true};
});
