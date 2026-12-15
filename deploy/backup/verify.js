// Decides whether a restored copy matches the backup it came from. Pure function: no database access.
//
// A backup is taken while the platform keeps writing, so its document counts are bracketed: `before` is counted
// just before the dump starts and `after` just after it ends. A faithful restore of a collection holds a number of
// documents between the two. Counts outside that range mean documents were lost or invented. An empty backup proves
// nothing, so it fails unless the caller says empty is expected.
//
// before, after, restored: { "db.collection": documentCount }
function verify(before, after, restored, opts) {
  const allowEmpty = !!(opts && opts.allowEmpty);
  const problems = [];
  const names = Object.keys(before);
  if (names.length === 0 && !allowEmpty) problems.push("the backup lists no collections");
  let documents = 0;
  for (const ns of names) {
    const lo = before[ns];
    const hi = Object.prototype.hasOwnProperty.call(after, ns) ? after[ns] : undefined;
    const got = Object.prototype.hasOwnProperty.call(restored, ns) ? restored[ns] : undefined;
    if (got === undefined) { problems.push(`${ns}: missing after restore (backup had ${lo})`); continue; }
    documents += got;
    if (hi === undefined) { if (got < lo) problems.push(`${ns}: restored ${got}, expected at least ${lo}`); continue; }
    if (got < Math.min(lo, hi) || got > Math.max(lo, hi)) {
      problems.push(`${ns}: restored ${got}, expected between ${Math.min(lo, hi)} and ${Math.max(lo, hi)}`);
    }
  }
  if (!allowEmpty && names.length > 0 && documents === 0) problems.push("the restored copy holds no documents");
  return { ok: problems.length === 0, problems, collections: names.length, documents };
}
if (typeof module !== "undefined" && module.exports) module.exports = { verify };
