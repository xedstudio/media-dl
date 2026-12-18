async function record(value) {
  const db = await new Promise((resolve,reject) => {
    const req = indexedDB.open('media-dl',1);
    req.onupgradeneeded = () => req.result.createObjectStore('devices');
    req.onsuccess = () => resolve(req.result);
    req.onerror = () => reject(req.error);
  });
  try {
    return await new Promise((resolve,reject) => {
      const tx = db.transaction('devices',value ? 'readwrite' : 'readonly');
      const store = tx.objectStore('devices');
      const req = value ? store.put(value,'current') : store.get('current');
      tx.oncomplete = () => resolve(req.result);
      tx.onabort = () => reject(tx.error);
    });
  } finally { db.close(); }
}

async function pairDevice(code) {
  const response = await fetch('https://api.xedstudio.com/media/api/pair', {
    method:'POST', redirect:'error', cache:'no-store', signal:AbortSignal.timeout(15000),
    headers:{'Content-Type':'application/json'}, body:JSON.stringify({code,client:'Chrome'})
  });
  if (!response.ok) throw Error('Pairing failed. Request a fresh code.');
  const {id,token} = await response.json();
  const key = await crypto.subtle.generateKey({name:'AES-GCM',length:256},false,['encrypt','decrypt']);
  const iv = crypto.getRandomValues(new Uint8Array(12));
  const data = await crypto.subtle.encrypt({name:'AES-GCM',iv},key,new TextEncoder().encode(token));
  await record({id,key,iv,data});
  return id;
}

async function deviceToken() {
  const item = await record();
  if (!item) return null;
  const data = await crypto.subtle.decrypt({name:'AES-GCM',iv:item.iv},item.key,item.data);
  return new TextDecoder().decode(data);
}
