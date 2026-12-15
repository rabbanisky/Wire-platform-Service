// mongosh script: prints {"db.collection": documentCount} for every application collection, as one JSON line.
// Used before and after a dump (see mongo-backup.yaml.tmpl) and after a restore (restore-test.yaml.tmpl).
const skip = ["admin", "local", "config"];
const out = {};
db.getMongo().getDBNames().filter((n) => !skip.includes(n)).forEach((n) => {
  const d = db.getSiblingDB(n);
  d.getCollectionInfos({ type: "collection" }).filter((c) => !c.name.startsWith("system.")).forEach((c) => {
    out[n + "." + c.name] = d.getCollection(c.name).countDocuments({});
  });
});
print(JSON.stringify(out));
