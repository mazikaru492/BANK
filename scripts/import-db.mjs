import mysql from 'mysql2/promise';
import { readFile } from 'node:fs/promises';
import { connectionOptions, sessionSchema, featureSchema } from '../lib/db.mjs';
import { dropLegacyPinColumn, insertDumpRows, migrateLegacyPins } from '../lib/pin-migration.mjs';
import { readBankDump } from '../lib/sql-dump.mjs';

const source = process.argv[2];
if (!source) {
  console.error('Usage: npm run db:import -- "C:\\Users\\yukij\\BANK 1.sql"');
  process.exit(1);
}
const dump = await readFile(source, 'utf8');
const tables = ['kokyaku_master', 'kouza_master', 'torihiki_table'];
const definitions = tables.map(table => {
  const create = dump.match(new RegExp('CREATE TABLE `' + table + '` \\([\\s\\S]*?\\) ENGINE=[^;]+;'))?.[0];
  if (!create) throw new Error(`Missing table definition: ${table}`);
  return create.replace('CREATE TABLE', 'CREATE TABLE IF NOT EXISTS');
});
const options = connectionOptions();
const { database, ...serverOptions } = options;
const connection = await mysql.createConnection(serverOptions);
try {
  await connection.query('CREATE DATABASE IF NOT EXISTS ?? CHARACTER SET utf8mb4', [database]);
  await connection.changeUser({ database });
  for (const definition of definitions) await connection.query(definition);
  await connection.query(sessionSchema);
  for (const statement of featureSchema()) await connection.query(statement);
  const counts = [];
  for (const table of tables) {
    const [[row]] = await connection.query('SELECT COUNT(*) AS count FROM ??', [table]);
    counts.push(Number(row.count));
  }
  const hasData = counts.some(count => count > 0);
  if (hasData && (!counts[0] || !counts[1])) throw new Error('Database is partially populated; import stopped to preserve existing data.');
  await connection.beginTransaction();
  try {
    await migrateLegacyPins(connection);
    await connection.commit();
  } catch (error) {
    await connection.rollback();
    throw error;
  }
  await dropLegacyPinColumn(connection);
  if (!hasData) {
    await connection.beginTransaction();
    try {
      await insertDumpRows(connection, readBankDump(dump));
      await connection.commit();
    } catch (error) {
      await connection.rollback();
      throw error;
    }
  }
  console.log(hasData ? 'Existing bank data retained; legacy PIN migration complete.' : 'Imported SQL data with hashed PINs.');
  for (const table of tables) {
    const [[row]] = await connection.query('SELECT COUNT(*) AS count FROM ??', [table]);
    console.log(`${table}: ${row.count} rows`);
  }
} finally {
  await connection.end();
}
