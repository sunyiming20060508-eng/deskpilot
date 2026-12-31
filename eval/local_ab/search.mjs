// Run from a scratch directory with a local PGlite installation.
import { createRequire } from 'node:module'
import { readFileSync } from 'node:fs'
const load = createRequire(process.cwd() + '/entry.cjs')
const { PGlite } = load('@electric-sql/pglite')
const { vector } = load('@electric-sql/pglite/vector')
const { docs, queries } = JSON.parse(readFileSync(0, 'utf8'))
const db = new PGlite({extensions: {vector}})
await db.exec(`CREATE EXTENSION vector;
  CREATE TABLE chunks(id int, tenant int, status text, version int, current_version int,
    embedding vector(2560), tsv tsvector);`)
for (const [i,d] of docs.entries()) {
  await db.query("INSERT INTO chunks VALUES ($1,$2,$3,$4,$5,$6,to_tsvector('simple',$7))",
    [i,d.tenant,d.status,d.version,d.current,JSON.stringify(d.vec),d.tsv])
}
const scope = "tenant=$1 AND status='PUBLISHED' AND version=current_version"
const vec = "SELECT id,1-(embedding <=> $2::vector) AS sim FROM chunks WHERE " +
  scope + " ORDER BY embedding <=> $2::vector,id LIMIT 20"
const fts = "SELECT id,1-(embedding <=> $2::vector) AS sim,ts_rank_cd(tsv,q) AS rank " +
  "FROM chunks,to_tsquery('simple',$3) q WHERE " + scope + " AND tsv @@ q ORDER BY rank DESC,id LIMIT 20"
const result = {}
for (const {id,tenant,v,tsq} of queries) {
  const args=[tenant,JSON.stringify(v)]
  const start=performance.now()
  const a=await db.query(vec,args)
  const mid=performance.now()
  const b=tsq ? await db.query(fts,[...args,tsq]) : {rows:[]}
  result[id]={a:a.rows,b:b.rows,vec_ms:mid-start,fts_ms:performance.now()-mid}
}
await db.close()
console.log(JSON.stringify(result))
