// Preserve the authenticated Android wire format, not its historical auth bugs.
import { fail, object, body, noBody, query, mainIdentity, username, text, publicKey,
  statement as q, rows, atomic, guard, unbase64, subject, DAY } from './common.js';
import { legacyPeer, legacySend, legacyAlgorithm } from './android.js';
import { visible } from './social.js';
export async function legacy(req, env, db, url, deps) {
  const path = url.pathname; const now = deps.now();
  if (path === '/chat/ping') {
    query(url, []); await noBody(req);
    return { ok: true, ts: now, mode: 'd1', protocol: 'legacy-d1', retention: 'operator-managed',
      limits: { page: 500 }, v2_path: '/chat/v2/capabilities' };
  }
  if (path.startsWith('/chat/key/')) {
    query(url, ['algorithm']); await noBody(req); let user;
    try { user = decodeURIComponent(path.slice(10)); } catch { fail(400, 'INVALID_REQUEST'); }
    username(user);
    // 算法必须由"请求方当前实际使用的曲线"决定，不能靠 users 表的旧值去猜。
    //
    // 原来的写法是拿"我"在 users 表里的公钥反推算法，再要求对端返回同算法的公钥。
    // users 表是历次登记覆盖写的结果，一旦本机换过曲线而这行还没跟上，
    // 就会把 P-256 分发给一个已经在用 X25519 的客户端 —— 两端曲线不同，
    // 会话密钥必然算不出同一个值，对方的消息也就永远解不开。
    //
    // 改成：优先采用客户端显式声明的 ?algorithm=；没声明才回退到旧推断。
    // 声明与实际不符时 legacyPeer 会以 LEGACY_ALGORITHM_MISMATCH 失败，
    // 不会静默给错曲线。
    let algorithm;
    const declared = (url.searchParams.get('algorithm') || '').toUpperCase();
    if (declared === 'X25519' || declared === 'P256') {
      algorithm = declared;
    } else if (req.headers.has('Authorization')) {
      const identity = await mainIdentity(req, deps.fetch);
      const own = await q(db, 'SELECT public_key FROM users WHERE username=?', identity.username).first();
      if (own) algorithm = await legacyAlgorithm(own.public_key);
    }
    const peer = await legacyPeer(db, user, algorithm);
    return { ok: true, data: { userId: user, publicKey: peer.public_key, algorithm: peer.algorithm } };
  }
  const identity = await mainIdentity(req, deps.fetch);const me=identity.username;const owner=subject(identity);
  await atomic(db,[q(db,`INSERT INTO v2_accounts(subject,username) VALUES(?,?)
    ON CONFLICT(subject) DO UPDATE SET username=excluded.username`,owner,me)],'IDENTITY_CONFLICT');
  if (path === '/chat/key') {
    query(url, []); const b = object(await body(req), ['publicKey'], ['userId', 'username', 'expectedPublicKey']);
    if ((b.userId !== undefined && b.userId !== me) || (b.username !== undefined && b.username !== me)) fail(403, 'FORBIDDEN');
    let valid = false;
    for (const algorithm of ['X25519', 'P256']) {
      try { await publicKey(algorithm, b.publicKey); valid = true; break; } catch { /* Try the other legacy format. */ }
    }
    if (!valid) fail(400, 'INVALID_REQUEST');
    const binding=await q(db,'SELECT device_id FROM v2_legacy_bindings WHERE subject=? AND enabled=1',owner).first();
    if(binding){
      const bound=await legacyPeer(db,me,await legacyAlgorithm(b.publicKey));
      if(bound.public_key!==b.publicKey)fail(409,'LEGACY_ACCOUNT_ALREADY_IN_USE');
      return {ok:true,userId:me};
    }
    const old = await q(db, 'SELECT public_key FROM users WHERE username=?', me).first();
    if (old && old.public_key !== b.publicKey) {
      if (old.public_key !== b.expectedPublicKey) fail(409, 'KEY_CHANGE_REQUIRES_CONFIRMATION');
      const result = await q(db, 'UPDATE users SET public_key=?,updated_at=? WHERE username=? AND public_key=?', b.publicKey, now, me, b.expectedPublicKey).run();
      if (!result.meta.changes) fail(409, 'KEYSET_CHANGED');
    } else if (!old) {
      await q(db, `INSERT INTO users(username,public_key,updated_at) VALUES(?,?,?) ON CONFLICT(username) DO NOTHING`, me, b.publicKey, now).run();
      const row = await q(db, 'SELECT public_key FROM users WHERE username=?', me).first();
      if (row.public_key !== b.publicKey) fail(409, 'KEYSET_CHANGED');
    }
    await atomic(db,[guard(db,'EXISTS(SELECT 1 FROM users WHERE username=? AND public_key=?)',me,b.publicKey),
      q(db,'INSERT INTO v2_legacy_users(username,subject) VALUES(?,?) ON CONFLICT(username) DO UPDATE SET subject=excluded.subject',me,owner)]);
    return { ok: true, userId: me };
  }
  if (path === '/chat/send') {
    query(url, []); const b = object(await body(req), ['to', 'msgId', 'cipher', 'ts'], ['from']);
    username(b.to); text(b.msgId); text(b.cipher, 24000);
    if (b.from !== undefined && b.from !== me) fail(403, 'FORBIDDEN');
    if (!Number.isSafeInteger(b.ts) || b.ts < 0) fail(400, 'INVALID_REQUEST');
    const parts = b.cipher.split(':');
    if (parts.length !== 2 || unbase64(parts[0], 12).length !== 12 || unbase64(parts[1], 16400).length < 16) fail(400, 'INVALID_REQUEST');
    if(await q(db,'SELECT 1 FROM v2_legacy_bindings WHERE subject=? AND enabled=1',owner).first())fail(409,'LEGACY_PRIMARY_DEVICE_REQUIRED');
    return legacySend(db,env,me,{to:b.to,msgId:b.msgId,cipher:b.cipher,ts:b.ts},now);
  }
  if (path === '/chat/pull') {
    query(url, ['cursor', 'since', 'limit']); await noBody(req);
    if (url.searchParams.has('since') && url.searchParams.get('since') !== '0') fail(409, 'LEGACY_CURSOR_UNSUPPORTED');
    const cursor = url.searchParams.get('cursor') ?? '0'; const limit = url.searchParams.get('limit') ?? '200';
    if (!/^(0|[1-9][0-9]*)$/.test(cursor) || !Number.isSafeInteger(Number(cursor))
        || !/^[1-9][0-9]{0,2}$/.test(limit) || Number(limit) > 500) fail(400, 'INVALID_REQUEST');
    // Advance over filtered rows too: hiding a page must not strand the cursor.
    const list=await rows(q(db,`WITH v AS(SELECT ? AS owner,? AS now)
      SELECT old.seq,old.msg_id AS msgId,old.from_user AS 'from',old.to_user AS 'to',old.cipher,old.ts,
      CASE WHEN m.message_id IS NULL THEN 0 ELSE (${visible()}) END AS allowed
      FROM messages old CROSS JOIN v LEFT JOIN v2_legacy_link l ON l.legacy_seq=old.seq
      LEFT JOIN v2_messages m ON m.message_id=l.message_id
      WHERE(old.from_user=? OR old.to_user=?) AND old.seq>? ORDER BY old.seq LIMIT ?`,owner,now,me,me,Number(cursor),Number(limit)+1));
    const page=list.slice(0,Number(limit));
    return {ok:true,data:page.filter(r=>r.allowed).map(({allowed,...r})=>r),next_cursor:page.at(-1)?.seq??Number(cursor),has_more:list.length>Number(limit),server_time_ms:now};
  }
  if (path === '/chat/read' && req.method === 'GET') {
    query(url, ['peerId']); await noBody(req); const peer = username(url.searchParams.get('peerId'));
    const peerOwner=await q(db,'SELECT subject FROM v2_accounts WHERE username=?',peer).first();
    const mine=await q(db,`SELECT MAX(old.seq) AS upto_seq FROM messages old
      JOIN v2_legacy_link l ON l.legacy_seq=old.seq JOIN v2_messages m ON m.message_id=l.message_id
      JOIN v2_reads r ON r.conversation_id=m.conversation_id AND r.reader=?
      WHERE m.sender=? AND m.recipient=? AND m.seq<=r.upto_seq`,owner,peerOwner?.subject??'',owner).first();
    const theirs=await q(db,`SELECT MAX(old.seq) AS upto_seq FROM messages old
      JOIN v2_legacy_link l ON l.legacy_seq=old.seq JOIN v2_messages m ON m.message_id=l.message_id
      JOIN v2_reads r ON r.conversation_id=m.conversation_id AND r.reader=?
      WHERE m.sender=? AND m.recipient=? AND m.seq<=r.disclosed_seq`,peerOwner?.subject??'',owner,peerOwner?.subject??'').first();
    return { ok: true, data: { peerId: peer, own_upto: mine?.upto_seq ?? 0, peer_upto: theirs?.upto_seq ?? 0 } };
  }
  if (path === '/chat/read') {
    query(url, []); const b = object(await body(req), ['peerId', 'upto']); const peer = username(b.peerId);
    if (!Number.isSafeInteger(b.upto) || b.upto <= 0) fail(400, 'INVALID_READ_POSITION');
    if (!await q(db, 'SELECT 1 FROM messages WHERE seq=? AND from_user=? AND to_user=?', b.upto, peer, me).first()) fail(400, 'INVALID_READ_POSITION');
    const mapped=await q(db,`WITH v AS(SELECT ? AS owner,? AS now)
      SELECT m.seq,m.conversation_id FROM v2_legacy_link l CROSS JOIN v JOIN v2_messages m ON m.message_id=l.message_id
      WHERE l.legacy_seq=? AND m.recipient=? AND ${visible()}`,owner,now,b.upto,owner).first();
    if(!mapped)fail(400,'INVALID_READ_POSITION');
    const statements=[q(db, `INSERT INTO reads(reader,peer,upto_seq,updated_at) VALUES(?,?,?,?)
      ON CONFLICT(reader,peer) DO UPDATE SET upto_seq=MAX(reads.upto_seq,excluded.upto_seq),
      updated_at=CASE WHEN excluded.upto_seq>reads.upto_seq THEN excluded.updated_at ELSE reads.updated_at END`, me, peer, b.upto, now)];
    if(mapped)statements.push(q(db,`INSERT INTO v2_reads(conversation_id,reader,upto_seq,read_at,disclosed_seq)
      VALUES(?,?,?,?,CASE WHEN COALESCE((SELECT read_receipts FROM v2_preferences WHERE subject=?),1)=1 THEN ? ELSE 0 END)
      ON CONFLICT(conversation_id,reader) DO UPDATE SET upto_seq=MAX(upto_seq,excluded.upto_seq),disclosed_seq=MAX(disclosed_seq,excluded.disclosed_seq),
      read_at=CASE WHEN excluded.upto_seq>upto_seq THEN excluded.read_at ELSE read_at END`,mapped.conversation_id,owner,mapped.seq,now,owner,mapped.seq),
      q(db,`INSERT INTO v2_events(device_id,dedup,type,payload,expires_at)
        SELECT d.device_id,'read:'||r.conversation_id||':'||r.reader||':'||r.upto_seq,'read',
        json_object('type','read','conversation_id',r.conversation_id,'reader_subject',r.reader,'up_to_conversation_seq',CAST(r.upto_seq AS TEXT),'read_at_ms',r.read_at),?
        FROM v2_reads r JOIN v2_conversations c ON c.conversation_id=r.conversation_id JOIN v2_devices d ON d.subject IN(c.a,c.b) AND d.active=1 AND d.revoked=0
        WHERE r.conversation_id=? AND r.reader=? AND(d.subject=r.reader OR COALESCE((SELECT read_receipts FROM v2_preferences WHERE subject=r.reader),1)=1)
        ON CONFLICT(device_id,dedup) DO NOTHING`,now+30*DAY,mapped.conversation_id,owner));
    await atomic(db,statements);
    return { ok: true };
  }
  // ---------------- Device registration (first-launch handshake) ----------------
  // Client reports platform + device_code (derived from account id, stable across
  // reinstalls). Server records it and hands back the chat node for that platform.
  if (path === '/chat/device/register' && req.method === 'POST') {
    query(url, []);
    const b = object(await body(req), ['device_code', 'platform'], ['app_version']);
    if (typeof b.device_code !== 'string' || !/^[0-9a-f]{64}$/.test(b.device_code)) fail(400, 'INVALID_REQUEST');
    if (b.platform !== 'android' && b.platform !== 'ios') fail(400, 'INVALID_REQUEST');
    text(b.app_version, 32);
    await atomic(db, [q(db, `INSERT INTO device_registry(subject,device_code,platform,app_version,first_seen,last_seen)
      VALUES(?,?,?,?,?,?)
      ON CONFLICT(subject,device_code) DO UPDATE SET platform=excluded.platform,
        app_version=excluded.app_version, last_seen=excluded.last_seen`,
      owner, b.device_code, b.platform, b.app_version || '', now, now)]);
    const NODES = {
      android: { chat_base: 'https://nu-pe-chat.cc.cd', entry_prefix: '/Android', protocol: 'v1-legacy' },
      ios:     { chat_base: 'https://nu-pe-chat.cc.cd', entry_prefix: '/iOS',     protocol: 'v2' }
    };
    const node = NODES[b.platform];
    return { ok: true, data: { platform: b.platform, chat_base: node.chat_base,
      entry_prefix: node.entry_prefix, protocol: node.protocol, registered_at_ms: now } };
  }

  // ---------------- Private key backup (B1 password + B3 recovery code) ----------------
  // Both blobs are client-side PBKDF2/AES-GCM ciphertext. The server stores them
  // but cannot decrypt: no password, no recovery code. E2EE is not weakened.
  // Accept PUT (proper) and POST (fallback path when a proxy degrades PUT).
  // Both are idempotent upserts, so the verb carries no extra meaning.
  if (path === '/chat/key-backup' && (req.method === 'PUT' || req.method === 'POST')) {
    query(url, []);
    const b = object(await body(req), ['pwd_blob', 'code_blob', 'code_hash', 'kdf']);
    text(b.pwd_blob, 8000); text(b.code_blob, 8000); text(b.kdf, 64);
    if (typeof b.code_hash !== 'string' || !/^[0-9a-f]{64}$/.test(b.code_hash)) fail(400, 'INVALID_REQUEST');
    // Optional password-wrapped recovery code (lets the user re-view it after re-entering password).
    const viewBlob = typeof b.code_view_blob === 'string' ? text(b.code_view_blob, 8000) : null;
    const viewKdf = typeof b.code_view_kdf === 'string' ? text(b.code_view_kdf, 64) : null;
    await atomic(db, [q(db, `INSERT INTO v2_key_backups(subject,pwd_blob,code_blob,code_hash,kdf,updated_at,code_view_blob,code_view_kdf)
      VALUES(?,?,?,?,?,?,?,?)
      ON CONFLICT(subject) DO UPDATE SET pwd_blob=excluded.pwd_blob, code_blob=excluded.code_blob,
        code_hash=excluded.code_hash, kdf=excluded.kdf, updated_at=excluded.updated_at,
        code_view_blob=COALESCE(excluded.code_view_blob, v2_key_backups.code_view_blob),
        code_view_kdf=COALESCE(excluded.code_view_kdf, v2_key_backups.code_view_kdf)`,
      owner, b.pwd_blob, b.code_blob, b.code_hash, b.kdf, now, viewBlob, viewKdf)]);
    return { ok: true, data: { updated_at_ms: now } };
  }
  if (path === '/chat/key-backup' && req.method === 'GET') {
    query(url, []); await noBody(req);
    const row = await q(db, 'SELECT pwd_blob,code_blob,kdf,updated_at FROM v2_key_backups WHERE subject=?', owner).first();
    if (!row) fail(404, 'BACKUP_NOT_FOUND');
    return { ok: true, data: { pwd_blob: row.pwd_blob, code_blob: row.code_blob,
      kdf: row.kdf, updated_at_ms: row.updated_at } };
  }
  if (path === '/chat/key-backup/lookup' && req.method === 'POST') {
    query(url, []);
    const b = object(await body(req), ['code_hash']);
    if (typeof b.code_hash !== 'string' || !/^[0-9a-f]{64}$/.test(b.code_hash)) fail(400, 'INVALID_REQUEST');
    const row = await q(db, `SELECT pwd_blob,code_blob,kdf,updated_at FROM v2_key_backups
      WHERE subject=? AND code_hash=?`, owner, b.code_hash).first();
    if (!row) fail(404, 'CODE_MISMATCH');
    return { ok: true, data: { pwd_blob: row.pwd_blob, code_blob: row.code_blob,
      kdf: row.kdf, updated_at_ms: row.updated_at } };
  }
  if (path === '/chat/key-backup/code-view' && req.method === 'GET') {
    query(url, []); await noBody(req);
    const row = await q(db, 'SELECT code_view_blob,code_view_kdf,updated_at FROM v2_key_backups WHERE subject=?', owner).first();
    if (!row) fail(404, 'BACKUP_NOT_FOUND');
    if (!row.code_view_blob) fail(404, 'CODE_VIEW_UNAVAILABLE');
    return { ok: true, data: { code_view_blob: row.code_view_blob, code_view_kdf: row.code_view_kdf || '', updated_at_ms: row.updated_at } };
  }
  if (path === '/chat/key-backup' && req.method === 'DELETE') {
    query(url, []); await noBody(req);
    await q(db, 'DELETE FROM v2_key_backups WHERE subject=?', owner).run();
    return { ok: true };
  }

  // ---------------- 更好的兼容性（自愿开启） ----------------
  // 用户主动开启后，客户端把「用登录密码加密的私钥」上传到这里；服务端仍拿不到明文。
  // 同时客户端会把聊天原文发送到这里（保留 30 天），用于跨设备算法不同时的转译与备份。
  if (path === '/chat/compat/key' && req.method === 'PUT') {
    query(url, []);
    const b = object(await body(req), ['key_blob', 'kdf', 'algorithm', 'public_key']);
    text(b.key_blob, 16000); text(b.kdf, 64); text(b.algorithm, 32); text(b.public_key, 2000);
    await atomic(db, [q(db, `INSERT INTO v2_compat_keys(subject,key_blob,kdf,algorithm,public_key,created_at,updated_at)
      VALUES(?,?,?,?,?,?,?)
      ON CONFLICT(subject) DO UPDATE SET key_blob=excluded.key_blob, kdf=excluded.kdf,
        algorithm=excluded.algorithm, public_key=excluded.public_key, updated_at=excluded.updated_at`,
      owner, b.key_blob, b.kdf, b.algorithm, b.public_key, now, now)]);
    return { ok: true, data: { enabled: true, updated_at_ms: now } };
  }
  if (path === '/chat/compat/key' && req.method === 'GET') {
    query(url, []); await noBody(req);
    const row = await q(db, 'SELECT algorithm,public_key,updated_at FROM v2_compat_keys WHERE subject=?', owner).first();
    return { ok: true, data: row ? { enabled: true, algorithm: row.algorithm, public_key: row.public_key, updated_at_ms: row.updated_at } : { enabled: false } };
  }
  if (path === '/chat/compat/key' && req.method === 'DELETE') {
    query(url, []); await noBody(req);
    await q(db, 'DELETE FROM v2_compat_keys WHERE subject=?', owner).run();
    return { ok: true, data: { enabled: false } };
  }
  if (path === '/chat/compat/messages' && req.method === 'POST') {
    query(url, []);
    const b = object(await body(req), ['message_id', 'peer', 'plaintext', 'algorithm']);
    text(b.message_id, 200); text(b.peer, 200); text(b.plaintext, 64000); text(b.algorithm, 32);
    const retention = 30 * DAY;
    await q(db, `INSERT INTO v2_compat_messages(message_id,sender,recipient,plaintext,algorithm,created_at,expires_at)
      VALUES(?,?,?,?,?,?,?)
      ON CONFLICT(message_id) DO NOTHING`,
      b.message_id, owner, b.peer, b.plaintext, b.algorithm, now, now + retention).run();
    return { ok: true, data: { retention_days: 30 } };
  }
  fail(404, 'NOT_FOUND');
}
