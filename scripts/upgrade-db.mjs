import { closePool, databaseConfigured, featureSchema, getPool } from '../lib/db.mjs';
import { dropLegacyPinColumn, migrateLegacyPins } from '../lib/pin-migration.mjs';

if (!databaseConfigured()) throw new Error('Configure DB_HOST or DATABASE_URL before upgrading.');
try {
  for (const statement of featureSchema()) await getPool().query(statement);
  const connection = await getPool().getConnection();
  let count;
  try {
    await connection.beginTransaction();
    count = await migrateLegacyPins(connection);
    await connection.commit();
  } catch (error) {
    await connection.rollback();
    throw error;
  } finally { connection.release(); }
  await dropLegacyPinColumn(getPool());
  console.log(`Feature tables ready. Migrated legacy PINs: ${count}.`);
} finally { await closePool(); }
