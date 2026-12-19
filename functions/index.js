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
