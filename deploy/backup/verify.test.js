// node deploy/backup/verify.test.js
const assert = require("assert");
const { verify } = require("./verify.js");
let n = 0;
const t = (name, fn) => { fn(); n++; console.log("PASS " + name); };

t("exact match passes", () => assert.ok(verify({ "a.x": 5 }, { "a.x": 5 }, { "a.x": 5 }).ok));
t("writes during the dump are tolerated", () => assert.ok(verify({ "a.x": 5 }, { "a.x": 9 }, { "a.x": 7 }).ok));
t("fewer documents than before the dump fails", () => {
  const r = verify({ "a.x": 5 }, { "a.x": 9 }, { "a.x": 4 });
  assert.ok(!r.ok); assert.match(r.problems[0], /a\.x: restored 4/);
});
t("more documents than after the dump fails", () => assert.ok(!verify({ "a.x": 5 }, { "a.x": 6 }, { "a.x": 8 }).ok));
t("a missing collection fails", () => {
  const r = verify({ "a.x": 5, "a.y": 1 }, { "a.x": 5, "a.y": 1 }, { "a.x": 5 });
  assert.ok(!r.ok); assert.match(r.problems[0], /a\.y: missing/);
});
t("an empty collection that restores empty passes", () => assert.ok(verify({ "a.x": 5, "a.y": 0 }, { "a.x": 5, "a.y": 0 }, { "a.x": 5, "a.y": 0 }).ok));
t("an empty backup fails unless allowed", () => {
  assert.ok(!verify({}, {}, {}).ok);
  assert.ok(verify({}, {}, {}, { allowEmpty: true }).ok);
});
t("all-zero counts fail unless allowed", () => {
  assert.ok(!verify({ "a.x": 0 }, { "a.x": 0 }, { "a.x": 0 }).ok);
  assert.ok(verify({ "a.x": 0 }, { "a.x": 0 }, { "a.x": 0 }, { allowEmpty: true }).ok);
});
t("extra restored collections are ignored", () => assert.ok(verify({ "a.x": 1 }, { "a.x": 1 }, { "a.x": 1, "b.z": 3 }).ok));
t("a collection absent from the after counts needs at least the before count", () => {
  assert.ok(verify({ "a.x": 2 }, {}, { "a.x": 2 }).ok);
  assert.ok(!verify({ "a.x": 2 }, {}, { "a.x": 1 }).ok);
});
t("a count that is 0 is not mistaken for missing", () => assert.ok(verify({ "a.x": 3, "a.y": 0 }, { "a.x": 3, "a.y": 0 }, { "a.x": 3, "a.y": 0 }).ok));
console.log(`${n} passed`);
