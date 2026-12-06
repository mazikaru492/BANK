import { createPinHash } from './credentials.mjs';
import { table } from './db.mjs';

// The caller owns the transaction. PIN hashes and removal of plaintext commit together.
export async function migrateLegacyPins(connection) {
  const accounts = table('kouza_master');
  const credentials = table('bank_registered_accounts');
  const [rows] = await connection.execute(`SELECT account_id, bank_code, branch_id, account_number, pin
    FROM ${accounts} WHERE pin IS NULL OR pin <> ? ORDER BY account_id FOR UPDATE`, ['WEB']);
  for (const row of rows) {
    const [[existing]] = await connection.execute(`SELECT account_id FROM ${credentials} WHERE account_id=?`, [row.account_id]);
    if (!existing) {
      const pin = String(row.pin ?? '');
      if (!/^[0-9]{1,4}$/.test(pin)) throw new Error('旧口座に移行できない形式のPINがあります。移行を取り消しました。');
      const pinHash = await createPinHash(pin.padStart(4, '0'));
      await connection.execute(`INSERT INTO ${credentials} (account_id, bank_code, branch_code, account_number, pin_hash)
        VALUES (?, ?, ?, ?, ?)`, [row.account_id, String(row.bank_code).padStart(4, '0'),
        String(row.branch_id).padStart(3, '0'), String(row.account_number).padStart(7, '0'), pinHash]);
    }
    await connection.execute(`UPDATE ${accounts} SET pin=? WHERE account_id=?`, ['WEB', row.account_id]);
  }
  return rows.length;
}
