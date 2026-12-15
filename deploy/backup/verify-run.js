// mongosh script for the restore test: compares the restored copy with the counts taken around the dump.
// Reads /work/before.json and /work/after.json, prints one RESULT line, exits non-zero on any problem.
const fs = require("fs");
const { verify } = require("/scripts/verify.js");
const read = (f) => JSON.parse(fs.readFileSync(f, "utf8").trim().split("\n").pop());
const before = read("/work/before.json");
const after = read("/work/after.json");
const restored = {};
db.getMongo().getDBNames().filter((n) => !["admin", "local", "config"].includes(n)).forEach((n) => {
  const d = db.getSiblingDB(n);
  d.getCollectionInfos({ type: "collection" }).filter((c) => !c.name.startsWith("system.")).forEach((c) => {
    restored[n + "." + c.name] = d.getCollection(c.name).countDocuments({});
  });
});
const r = verify(before, after, restored, { allowEmpty: process.env.ALLOW_EMPTY === "true" });
print("RESULT " + JSON.stringify({ ok: r.ok, collections: r.collections, documents: r.documents, problems: r.problems }));
quit(r.ok ? 0 : 1);
