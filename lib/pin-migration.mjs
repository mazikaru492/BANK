import { createPinHash } from './credentials.mjs';
import { table } from './db.mjs';
import { dumpColumns } from './sql-dump.mjs';

export async function insertDumpRows(connection, data) {
  for (const [name, columns] of Object.entries(dumpColumns)) {
    const pinIndex = name === 'kouza_master' ? columns.indexOf('pin') : -1;
    const fields = columns.filter((_, index) => index !== pinIndex);
    const placeholders = fields.map(() => '?').join(', ');
    for (const row of data[name]) {
      await connection.execute(`INSERT INTO ${table(name)} (${fields.join(', ')}) VALUES (${placeholders})`, row.filter((_, index) => index !== pinIndex));
      if (pinIndex !== -1) await storeLegacyPin(connection, Object.fromEntries(columns.map((key, index) => [key, row[index]])));
    }
  }
}

export async function hasLegacyPinColumn(connection, accounts = table('kouza_master')) {
  const [schema, name] = accounts.includes('.') ? accounts.split('.') : [null, accounts];
  const [[column]] = await connection.execute(`SELECT column_name FROM information_schema.columns
    WHERE table_schema=${schema ? '?' : 'DATABASE()'} AND table_name=? AND column_name='pin'`, schema ? [schema, name] : [name]);
  return Boolean(column);
}

export async function storeLegacyPin(connection, row, credentials = table('bank_registered_accounts')) {
  const pin = String(row.pin ?? '');
  if (!/^[0-9]{1,4}$/.test(pin)) throw new Error('旧口座に移行できない形式のPINがあります。移行を取り消しました。');
  const pinHash = await createPinHash(pin.padStart(4, '0'));
  await connection.execute(`INSERT INTO ${credentials} (account_id, bank_code, branch_code, account_number, pin_hash)
    VALUES (?, ?, ?, ?, ?)`, [row.account_id, String(row.bank_code).padStart(4, '0'),
    String(row.branch_id).padStart(3, '0'), String(row.account_number).padStart(7, '0'), pinHash]);
}

// Hashes and plaintext removal commit together before dropping the old column.
export async function migrateLegacyPins(connection, accounts = table('kouza_master'), credentials = table('bank_registered_accounts')) {
  if (!await hasLegacyPinColumn(connection, accounts)) return 0;
  const [rows] = await connection.execute(`SELECT account_id, bank_code, branch_id, account_number, pin
    FROM ${accounts} WHERE pin IS NULL OR pin <> ? ORDER BY account_id FOR UPDATE`, ['WEB']);
  for (const row of rows) {
    const [[existing]] = await connection.execute(`SELECT account_id FROM ${credentials} WHERE account_id=?`, [row.account_id]);
    if (!existing) await storeLegacyPin(connection, row, credentials);
    await connection.execute(`UPDATE ${accounts} SET pin=? WHERE account_id=?`, ['WEB', row.account_id]);
  }
  return rows.length;
}

export async function dropLegacyPinColumn(connection, accounts = table('kouza_master')) {
  if (await hasLegacyPinColumn(connection, accounts)) await connection.execute(`ALTER TABLE ${accounts} DROP COLUMN pin`);
}
