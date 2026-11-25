#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""tools 门禁脚本的离线回归自测；运行：python tools/test_gate_scripts.py"""

import contextlib
import importlib.util
import io
import json
import sqlite3
import struct
import sys
import tempfile
import unittest
import zipfile
from pathlib import Path
from unittest import mock

TOOLS = Path(__file__).resolve().parent


def load_module(name, relative_path):
    spec = importlib.util.spec_from_file_location(name, TOOLS / relative_path)
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


baseline = load_module("check_test_baseline", "check_test_baseline.py")
room = load_module("verify_room_migrations", "db-verify/verify_room_migrations.py")
jlib = load_module("m0_jlib", "m0-verify/jlib.py")
maven = load_module("m0_maven_versions", "m0-verify/01_maven_versions.py")
elevation = load_module("m0_elevation", "m0-verify/12_elevation_services.py")
amap_inspect = load_module("m0_amap_inspect", "m0-verify/04_amap_jar_inspect.py")


class BaselineTest(unittest.TestCase):
    def test_comments_strings_and_qualified_annotations(self):
        source = '''
            /* @Test fun commented() {} */
            /** @Test fun documented() {} */
            /* outer /* @Test nested() {} */ still comment */
            val sample = """
                @Test fun stringExample() {}
            """
            // @Test fun lineComment() {}
            @Test fun real() {}
            @org.junit.jupiter.api.Test fun qualified() {}
            @TestOnly fun notATest() {}
        '''
        self.assertEqual(2, baseline.count_test_annotations(source))

    def test_count_tests_from_arbitrary_root(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            path = root / "module/src/test/kotlin/ExampleTest.kt"
            path.parent.mkdir(parents=True)
            path.write_text("@Test fun a() {}\n@Test fun b() {}\n", encoding="utf-8")
            self.assertEqual(
                [("module/src/test/kotlin/ExampleTest.kt", 2)],
                baseline.count_tests(root)[0],
            )

    def test_empty_tree_fails_and_threshold_is_enforced(self):
        with tempfile.TemporaryDirectory() as tmp:
            with mock.patch.object(baseline, "ROOT", Path(tmp)):
                with contextlib.redirect_stdout(io.StringIO()), contextlib.redirect_stderr(io.StringIO()):
                    self.assertEqual(1, baseline.main([]))
        with mock.patch.object(baseline, "count_tests", return_value=([("A.kt", 2)], 2)):
            with contextlib.redirect_stdout(io.StringIO()), contextlib.redirect_stderr(io.StringIO()):
                self.assertEqual(0, baseline.main(["--min", "2"]))
                self.assertEqual(1, baseline.main(["--min", "3"]))

    def test_negative_threshold_is_rejected(self):
        with self.assertRaises(Exception):
            baseline.nonnegative_int("-1")


class RoomVerificationTest(unittest.TestCase):
    def test_migration_1_2_preserves_route_hierarchy_with_foreign_keys(self):
        con = room.build_db(room.load_schema(1))
        try:
            con.execute("PRAGMA foreign_keys=ON")
            con.execute(
                "INSERT INTO planned_route VALUES "
                "('r1','旧线路','备注','MANUAL',1000,5000.0,300.0,280.0)",
            )
            con.execute(
                "INSERT INTO planned_leg VALUES "
                "('l1','r1','OUTBOUND',2500.0,180.0,160.0,45,'MODERATE','[[39.9,116.4]]')",
            )
            con.execute(
                "INSERT INTO planned_waypoint VALUES "
                "('w1','l1',0,39.9,116.4,'山口','MANUAL')",
            )
            migration = next(sqls for start, end, sqls in room.parse_migrations() if (start, end) == (1, 2))
            for sql in migration:
                con.execute(sql)
            self.assertEqual(
                [("r1", "旧线路", 300.0, 280.0)],
                con.execute("SELECT id, name, totalAscentM, totalDescentM FROM planned_route").fetchall(),
            )
            self.assertEqual(
                [("l1", "r1", 180.0, 160.0, "MODERATE")],
                con.execute(
                    "SELECT id, plannedRouteId, ascentM, descentM, difficulty FROM planned_leg",
                ).fetchall(),
            )
            self.assertEqual(
                [("w1", "l1", "山口")],
                con.execute("SELECT id, legId, name FROM planned_waypoint").fetchall(),
            )
            self.assertEqual([], con.execute("PRAGMA foreign_key_check").fetchall())
        finally:
            con.close()

    def test_composite_foreign_key_round_trip(self):
        schema = {"entities": [
            {"tableName": "parent", "fields": [
                {"columnName": "id", "affinity": "TEXT", "notNull": True},
                {"columnName": "code", "affinity": "TEXT", "notNull": True},
            ], "primaryKey": {"columnNames": ["id"]}},
            {"tableName": "child", "fields": [
                {"columnName": "a", "affinity": "TEXT", "notNull": True},
                {"columnName": "b", "affinity": "TEXT", "notNull": True},
            ], "foreignKeys": [{
                "table": "parent", "columns": ["a", "b"],
                "referencedColumns": ["id", "code"],
                "onUpdate": "NO ACTION", "onDelete": "CASCADE",
            }]},
        ]}
        con = room.build_db(schema)
        try:
            self.assertEqual([], room.diff(room.read_db(con), room.expected_from_schema(schema)))
            self.assertEqual(2, len(room.read_foreign_keys(con, "child")))
        finally:
            con.close()

    def test_index_owner_table_is_compared(self):
        actual = {"tables": {}, "indices": {"idx": {
            "table": "wrong", "columns": ["id"], "unique": False, "foreignKeys": [],
        }}}
        expected = {"tables": {}, "indices": {"idx": {
            "table": "right", "columns": ["id"], "unique": False, "foreignKeys": [],
        }}}
        self.assertTrue(any("所属表" in problem for problem in room.diff(actual, expected)))

    def test_default_normalization_preserves_room_semantics(self):
        self.assertEqual("'unknown'", room.normalize_default(" (('unknown')) "))
        self.assertNotEqual(room.normalize_default("'UNKNOWN'"), room.normalize_default("'unknown'"))
        self.assertNotEqual(room.normalize_default("'0'"), room.normalize_default("0"))
        self.assertNotEqual(room.normalize_default("0"), room.normalize_default("0.0"))

    def test_kotlin_unicode_and_escapes_are_decoded_without_mojibake(self):
        self.assertEqual("山\n\\", room.decode_kotlin_string(r"山\n\\"))
        with self.assertRaisesRegex(ValueError, "模板"):
            room.decode_kotlin_string("$table")

    def test_parser_accepts_only_literal_concatenation_and_checks_registry(self):
        source = r'''
            val MIGRATION_1_2 = object : Migration(1, 2) {
                override fun migrate(db: SupportSQLiteDatabase) {
                    // db.execSQL(variable) must not be parsed
                    db.execSQL(
                        "INSERT INTO t VALUES ('山', " +
                        "'\n')",
                    )
                }
            }
            val MIGRATIONS: Array<Migration> = arrayOf(MIGRATION_1_2)
        '''
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp) / "Migrations.kt"
            path.write_text(source, encoding="utf-8")
            parsed = room.parse_migrations(path, latest_version=2)
            self.assertEqual("INSERT INTO t VALUES ('山', '\n')", parsed[0][2][0])

            path.write_text(source.replace('"INSERT INTO t VALUES (\'山\', " +', '"INSERT" + suffix +'), encoding="utf-8")
            with self.assertRaisesRegex(ValueError, "字符串"):
                room.parse_migrations(path, latest_version=2)

            path.write_text(source.replace("arrayOf(MIGRATION_1_2)", "arrayOf()"), encoding="utf-8")
            with self.assertRaisesRegex(ValueError, "注册表"):
                room.parse_migrations(path, latest_version=2)

            path.write_text(source, encoding="utf-8")
            with self.assertRaisesRegex(ValueError, "迁移链不连续"):
                room.parse_migrations(path, latest_version=3)

            path.write_text(source.replace("db.execSQL(", "db.query("), encoding="utf-8")
            with self.assertRaisesRegex(ValueError, "不支持的 db 方法"):
                room.parse_migrations(path, latest_version=2)

    def test_unreconstructable_start_schema_blocks(self):
        entity = {"tableName": "t", "fields": [
            {"columnName": "id", "affinity": "TEXT", "notNull": True},
        ], "foreignKeys": [{"table": "p", "columns": [], "referencedColumns": [],
                             "onUpdate": "NO ACTION", "onDelete": "NO ACTION"}]}
        schema = {"database": {"entities": [entity]}}
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            for version in (1, 2):
                (root / f"{version}.json").write_text(json.dumps(schema), encoding="utf-8")
            output = io.StringIO()
            with mock.patch.object(room, "SCHEMA_DIR", root), \
                    mock.patch.object(room, "parse_migrations", return_value=[(1, 2, ["SELECT 1"])]), \
                    contextlib.redirect_stdout(output):
                self.assertEqual(1, room.main([]))
            self.assertIn("起点 schema", output.getvalue())


class M0VerificationTest(unittest.TestCase):
    @staticmethod
    def minimal_class():
        def u2(value):
            return struct.pack(">H", value)

        def utf8(value):
            raw = value.encode("utf-8")
            return b"\x01" + u2(len(raw)) + raw

        cp = utf8("com/example/Test") + b"\x07" + u2(1)
        cp += utf8("java/lang/Object") + b"\x07" + u2(3)
        return (b"\xca\xfe\xba\xbe" + u2(0) + u2(52) + u2(5) + cp
                + u2(0) + u2(2) + u2(4) + u2(0) + u2(0) + u2(0) + u2(0))

    def test_class_parser_resolves_class_references(self):
        parsed = jlib.parse_class(self.minimal_class())
        self.assertEqual("com/example/Test", parsed["name"])
        self.assertEqual("java/lang/Object", parsed["supers"])

    def test_jar_method_lookup_uses_shared_parser(self):
        blob = io.BytesIO()
        with zipfile.ZipFile(blob, "w") as archive:
            archive.writestr("com/example/Test.class", self.minimal_class())
        jar = jlib.Jar(blob.getvalue())
        self.assertEqual("com/example/Test", jar.methods_of(r"Test\.class$")["name"])

    def test_maven_check_exit_code_reflects_failures(self):
        target = [("Room", "repo", "androidx.room", "room-runtime", "2.6.1")]
        with mock.patch.object(maven, "TARGETS", target), \
                mock.patch.object(maven, "versions_of", return_value=(["2.6.1"], "2.6.1")), \
                mock.patch.object(maven, "fetch", return_value=(200, b"")), \
                contextlib.redirect_stdout(io.StringIO()):
            self.assertEqual(0, maven.main())
        with mock.patch.object(maven, "TARGETS", target), \
                mock.patch.object(maven, "versions_of", return_value=(["2.7.0"], "2.7.0")), \
                mock.patch.object(maven, "fetch", return_value=(200, b"")), \
                contextlib.redirect_stdout(io.StringIO()):
            self.assertEqual(1, maven.main())
        with mock.patch.object(maven, "TARGETS", target), \
                mock.patch.object(maven, "versions_of", return_value=(None, "timeout")), \
                mock.patch.object(maven, "fetch", return_value=(200, b"")), \
                contextlib.redirect_stdout(io.StringIO()):
            self.assertEqual(1, maven.main())
        with mock.patch.object(maven, "TARGETS", target), \
                mock.patch.object(maven, "versions_of", return_value=([], "?")), \
                mock.patch.object(maven, "fetch", return_value=(200, b"")), \
                contextlib.redirect_stdout(io.StringIO()):
            self.assertEqual(1, maven.main())

    def test_invalid_elevation_json_is_not_reported_as_success(self):
        response = mock.MagicMock()
        response.__enter__.return_value.read.return_value = b"not json"
        with mock.patch.object(elevation.urllib.request, "urlopen", return_value=response):
            ok, _dt, detail = elevation.call("test", "https://example.invalid", lambda value: value)
        self.assertFalse(ok)
        self.assertIn("JSON", detail)

    def test_amap_download_directory_is_portable_and_import_is_offline(self):
        expected = TOOLS / "m0-verify" / "dl"
        self.assertEqual(expected, Path(amap_inspect.OUT))
        self.assertNotIn(".tmp", amap_inspect.OUT)


if __name__ == "__main__":
    unittest.main(verbosity=2)
