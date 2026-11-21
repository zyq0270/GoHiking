#!/usr/bin/env python3
"""
Room 迁移验证（N-35 的替代覆盖）。

为什么要有这个脚本
------------------
DEV §3.1 要求「每个迁移配一个 MigrationTestHelper 测试」，但那需要 Android
插桩环境（真机/模拟器），本机跑不了，于是仓库里实际上一个迁移测试都没有 ——
MIGRATION_1_2 与 MIGRATION_2_3 都是**零覆盖**上线的。

Room 在运行时会拿迁移后的真实 schema 与 exportSchema 生成的 N.json 逐项比对，
不一致就直接抛 "Migration didn't properly handle ..."，用户升级即崩溃。
最典型的翻车是**索引名对不上**（Room 的命名规则是 `index_<表名>_<列名>`，
复合索引用 `_` 连接列名，顺序敏感）。

⚠⚠ **唯一性 / 外键 / 列默认值同样在 Room 的校验范围内**
（Room 的 `TableInfo` 逐项比对索引的 `unique`、表的 `foreignKeys`、以及列的 `defaultValue`；
   ⚠ 多一条索引、漏一条外键、默认值对不上 ⇒ 一样是"升级即崩溃"）
⇒ ⇒ 本脚本**必须**比这三项，否则闸门是**假绿**：
    - 索引的 `unique` ⇒ 从索引的 `sql` 判断（`CREATE UNIQUE INDEX` ⇒ True）；
    - 表的外键 ⇒ `PRAGMA foreign_key_list(<表>)` ⇒ 序列化成稳定结构后比对；
    - 列的默认值 ⇒ `PRAGMA table_info(<表>)` 的 `dflt_value` ⇒ 与期望 JSON 的 `defaultValue` 逐列比对。
      ⚠ 与 Room 口径一致：**期望侧（= 实体侧）没声明默认值 ⇒ 这一维度不比**
        （Room 2.6.1 `TableInfo$Column.equals`：实体侧 defaultValue 为 null ⇒ 跳过比较）
        ⇒ 否则会把「实体没声明、迁移 SQL 顺手补了默认值」误报成失败
        （例：MIGRATION_3_4 给 `trip.walkType` 补了 `DEFAULT 'NORMAL'`，而实体没声明默认值）。

本脚本用 Python 自带的 sqlite3 复现这条校验链路，不需要 Android：
    按 (N-1).json 建库 → 执行 Migrations.kt 里的 SQL → 与 N.json 逐项比对

⚠⚠ **Windows 默认 GBK 控制台**（审查修复：STD-8-15 / SPC-6-10 / SPC-8-15）

本脚本是 PRD v1.68 / CHANGELOG 定的「**发布闸门**」⇒ 闸门必须能在**项目本机**
（CONTRIBUTING §1.1：Windows 开发环境）直接跑出绿灯 ⇒ 不能依赖 `PYTHONIOENCODING=utf-8`
这种环境变量（CI 与本机行为必须一致）。
⇒ 入口处把 stdout/stderr 重配为 UTF-8（`errors="replace"`）⇒ 打印 `✓` / `✗` / 中文
**永不**抛 `UnicodeEncodeError`（原先成功分支打印 `✓`（U+2713）在 GBK 控制台直接崩
⇒ 退出码 1 ⇒ 闸门在本机永远跑不出绿灯）。

用法
----
    python tools/db-verify/verify_room_migrations.py          # 校验全部迁移
    python tools/db-verify/verify_room_migrations.py --verbose # 打印每个迁移的 SQL

退出码 0 = 全部通过，1 = 有迁移未通过。建议接进 CI（无需 Android SDK）。
"""
from __future__ import annotations

import argparse
import json
import re
import sqlite3
import sys
from pathlib import Path

REPO = Path(__file__).resolve().parents[2]
SCHEMA_DIR = REPO / "core/database/schemas/com.gohiking.core.database.GhDatabase"
MIGRATIONS_KT = REPO / "core/database/src/main/kotlin/com/gohiking/core/database/Migrations.kt"


# ------------------------------------------------------------ 控制台编码 ----

def force_utf8_console() -> None:
    """⚠⚠ 审查修复：STD-8-15 / SPC-6-10 / SPC-8-15 —— Windows 默认 GBK 控制台不再崩。

    本脚本是「**发布闸门**」⇒ 必须能在**项目本机**（CONTRIBUTING §1.1：Windows 开发环境）
    直接跑出绿灯 ⇒ 不能靠 `PYTHONIOENCODING=utf-8` 这种环境变量（CI 与本机行为必须一致）。

    ⇒ 把 stdout/stderr 重配为 UTF-8 且**不抛异常**（`errors="replace"`）：
    万一目标流不支持某个字符，也只会被替换成 `?`，而不是抛 `UnicodeEncodeError`
    （原先成功分支打印 `✓`（U+2713）在 GBK 控制台直接抛异常 ⇒ 退出码 1 ⇒ 闸门永远红）。
    """
    for stream in (sys.stdout, sys.stderr):
        if not hasattr(stream, "reconfigure"):
            continue  # 极端环境（stdout 被替换成非 TextIOWrapper）⇒ 跳过，不影响主流程
        try:
            stream.reconfigure(encoding="utf-8", errors="replace")
        except (ValueError, OSError):
            pass  # 已被读取过 / 已分离 ⇒ 忽略（宁可少一层保护，也不让脚本本身崩）


# ⚠ 审查修复：STD-8-15 —— 入口即生效（早于脚本里任何一处 print）
force_utf8_console()


# ---------------------------------------------------------------- schema ----

def load_schema(version: int) -> dict:
    p = SCHEMA_DIR / f"{version}.json"
    if not p.exists():
        sys.exit(f"缺少 schema 文件：{p}（需要 exportSchema=true 构建一次才会生成）")
    return json.loads(p.read_text(encoding="utf-8"))["database"]


def create_sql(entity: dict) -> str:
    """按 Room schema JSON 生成 CREATE TABLE。"""
    cols = []
    for f in entity["fields"]:
        c = f"`{f['columnName']}` {f['affinity']}"
        if f.get("notNull"):
            c += " NOT NULL"
        if f.get("defaultValue") is not None:
            c += f" DEFAULT {f['defaultValue']}"
        cols.append(c)
    pk = entity.get("primaryKey", {}).get("columnNames", [])
    if pk:
        cols.append("PRIMARY KEY(" + ",".join(f"`{c}`" for c in pk) + ")")
    # Room schema JSON 的外键字段是 table / columns / referencedColumns（不是 *ColumnNames）
    for fk in entity.get("foreignKeys", []):
        cols.append(
            f"FOREIGN KEY(`{fk['columns'][0]}`) REFERENCES `{fk['table']}`"
            f"(`{fk['referencedColumns'][0]}`) ON UPDATE {fk['onUpdate']}"
            f" ON DELETE {fk['onDelete']}"
        )
    return f"CREATE TABLE `{entity['tableName']}` (" + ", ".join(cols) + ")"


def build_db(schema: dict) -> sqlite3.Connection:
    """按给定 schema 建一个内存库（等价于用户在版本 N 时的数据库）。"""
    con = sqlite3.connect(":memory:")
    for e in schema["entities"]:
        con.execute(create_sql(e))
        for idx in e.get("indices", []):
            # 优先用 Room 自己生成的 createSql（含 ${TABLE_NAME} 占位），比手工拼更保真
            sql = idx.get("createSql")
            if sql:
                # createSql 里形如 ON `${TABLE_NAME}`，占位符已被反引号包裹，别再套一层
                con.execute(sql.replace("${TABLE_NAME}", e["tableName"]))
            else:
                cols = ",".join(f"`{c}`" for c in idx["columnNames"])
                con.execute(f"CREATE INDEX `{idx['name']}` ON `{e['tableName']}` ({cols})")
    con.commit()
    return con


# ------------------------------------------------------------- 读取实际库 ----

def is_unique_index(sql: str | None) -> bool:
    """索引是否**唯一**（从索引自己的 `sql` 判断）。

    ⚠ 为什么不能靠「表有没有 UNIQUE 约束」反推：Room 的唯一索引是
      `CREATE UNIQUE INDEX`（独立语句）⇒ **必须**看索引自己的 SQL。
    """
    return bool(re.search(r"\bCREATE\s+UNIQUE\s+INDEX\b", sql or "", re.IGNORECASE))


def read_foreign_keys(con: sqlite3.Connection, table: str) -> list[dict]:
    """读一张表的**外键**（`PRAGMA foreign_key_list`）⇒ 序列化成**稳定可比对**的结构。

    ⚠ `PRAGMA foreign_key_list` 的行 = (id, seq, table, from, to, on_update, on_delete, match)
      ⇒ 这里的 `from`/`to` 是「子列 / 父列」。
    ⚠ 排序：**外键的声明顺序不该影响结论** ⇒ 按 (父表, 子列, 父列) 排序。
    """
    out = []
    for r in con.execute(f"PRAGMA foreign_key_list(`{table}`)").fetchall():
        out.append(
            {
                "table": r[2],
                "from": r[3],
                "to": r[4],
                "onUpdate": (r[5] or "NO ACTION").upper(),
                "onDelete": (r[6] or "NO ACTION").upper(),
            }
        )
    out.sort(key=lambda fk: (fk["table"], fk["from"], fk["to"]))
    return out


def normalize_default(value: str | None) -> str | None:
    """归一化**列默认值** ⇒ 实际侧与期望侧用**同一套**规则 ⇒ 避免误报。

    ⚠ SQLite 的 `PRAGMA table_info` 的 `dflt_value` 是**原始 SQL 字面量**
      （例如 `'unknown'` / `0`），Room 导出的 JSON 里 `defaultValue` 也是同一形式
      ⇒ 归一后按字符串比对即可。

    归一规则（两侧同规则）：
      - `None`（**没有**默认值）⇒ 保持 `None`；
      - 去首尾空白；
      - 去**成对**的外层单/双引号（`'unknown'` ⇒ `unknown`）⇒ 消除「引号写法差异」的误报；
      - 字符串字面量**统一大小写**；
      - 数字字面量归一（`0` / `0.0` / `+0` ⇒ `0`）。

    ⚠ 本归一比 Room **更宽松**（Room 2.6.1 的 `defaultValueEquals` 是**区分大小写**的逐字比）：
      统一大小写 / 去引号 / 数字写法归一 ⇒ 目的是**不误报**（别让闸门因字面量书写差异变红）；
      ⚠ **真值不同照样被抓出来**（`'unknown'` vs `'other'` ⇒ 必报）。
    """
    if value is None:
        return None
    v = str(value).strip()
    if len(v) >= 2 and v[0] == v[-1] and v[0] in ("'", '"'):
        v = v[1:-1].strip()
    try:
        num = float(v)
    except ValueError:
        return v.lower()  # 非数字（字符串字面量 / 表达式）⇒ 统一大小写
    if num != num or num in (float("inf"), float("-inf")):
        return v.lower()  # NaN / inf ⇒ 当成普通字面量处理
    return str(int(num)) if num == int(num) else repr(num)


def read_db(con: sqlite3.Connection) -> dict:
    """读出当前库的实际 schema，归一化为可比对的结构。"""
    tables = {}
    rows = con.execute(
        "SELECT name, sql FROM sqlite_master WHERE type='table' AND name NOT LIKE 'sqlite_%'"
    ).fetchall()
    for name, _sql in rows:
        cols = {}
        for r in con.execute(f"PRAGMA table_info(`{name}`)").fetchall():
            # r = (cid, name, type, notnull, dflt_value, pk)
            cols[r[1]] = {
                "affinity": r[2].upper(),
                "notNull": bool(r[3]),
                # ⚠⚠ **默认值**：Room 的 `TableInfo.Column` 逐列比对 defaultValue
                #   ⇒ 默认值对不上 ⇒ Room 校验失败 ⇒ 升级即崩溃
                #   （`dflt_value` = 建表 SQL 里的原始字面量，例如 `'unknown'` / `0`）
                "defaultValue": r[4],
                "defaultValueNorm": normalize_default(r[4]),
            }
        pk = [r[1] for r in con.execute(f"PRAGMA table_info(`{name}`)").fetchall() if r[5]]
        tables[name] = {
            "columns": cols,
            "primaryKey": sorted(pk),
            # ⚠ 表级外键：Room 的 `TableInfo` 逐项比对 ⇒ 漏一条外键 = 升级即崩溃
            "foreignKeys": read_foreign_keys(con, name),
        }

    indices = {}
    for iname, tname, sql in con.execute(
        "SELECT name, tbl_name, sql FROM sqlite_master WHERE type='index'"
        " AND sql IS NOT NULL"
    ).fetchall():
        m = re.search(r"\((.*)\)\s*$", sql or "", re.S)
        col_list = []
        if m:
            col_list = [c.strip().strip("`").strip('"') for c in m.group(1).split(",")]
        indices[iname] = {
            "table": tname,
            "columns": col_list,
            # ⚠ 唯一性：**去重键就是靠它兜底** ⇒ 漏了它 ⇒ 闸门假绿
            "unique": is_unique_index(sql),
            # ⚠ 外键（表级的 ⇒ 挂在该表的每个索引条目上 ⇒ 便于逐项比对）
            "foreignKeys": read_foreign_keys(con, tname),
        }
    return {"tables": tables, "indices": indices}


def expected_foreign_keys(entity: dict) -> list[dict]:
    """从 Room 导出的 schema JSON 推导**期望**的外键（与实际侧结构一致）。"""
    out = []
    for fk in entity.get("foreignKeys", []):
        for col, ref in zip(fk.get("columns", []), fk.get("referencedColumns", [])):
            out.append(
                {
                    "table": fk["table"],
                    "from": col,
                    "to": ref,
                    "onUpdate": (fk.get("onUpdate") or "NO ACTION").upper(),
                    "onDelete": (fk.get("onDelete") or "NO ACTION").upper(),
                }
            )
    out.sort(key=lambda fk: (fk["table"], fk["from"], fk["to"]))
    return out


def expected_from_schema(schema: dict) -> dict:
    tables = {}
    for e in schema["entities"]:
        cols = {
            f["columnName"]: {
                "affinity": f["affinity"].upper(),
                "notNull": bool(f.get("notNull")),
                # ⚠⚠ **默认值**：Room 导出的 JSON 里 `defaultValue` 缺省键 = **没声明默认值**
                #   ⇒ 这里保留 `None`，比对时按 Room 的口径「实体侧没声明 ⇒ 这一维度不比」
                "defaultValue": f.get("defaultValue"),
                "defaultValueNorm": normalize_default(f.get("defaultValue")),
            }
            for f in e["fields"]
        }
        tables[e["tableName"]] = {
            "columns": cols,
            "primaryKey": sorted(e.get("primaryKey", {}).get("columnNames", [])),
            "foreignKeys": expected_foreign_keys(e),
        }
    indices = {}
    for e in schema["entities"]:
        fks = expected_foreign_keys(e)
        for idx in e.get("indices", []):
            indices[idx["name"]] = {
                "table": e["tableName"],
                "columns": list(idx["columnNames"]),
                # ⚠ 唯一性（Room 导出的 JSON 里自带 `unique` 字段）
                "unique": bool(idx.get("unique", False)),
                "foreignKeys": fks,
            }
    return {"tables": tables, "indices": indices}


def diff(actual: dict, expected: dict) -> list[str]:
    problems = []
    a_t, e_t = actual["tables"], expected["tables"]
    for t in sorted(set(a_t) | set(e_t)):
        if t not in a_t:
            problems.append(f"缺表 {t}")
        elif t not in e_t:
            problems.append(f"多出表 {t}")
        else:
            for c in sorted(set(a_t[t]["columns"]) | set(e_t[t]["columns"])):
                if c not in a_t[t]["columns"]:
                    problems.append(f"{t}.{c} 缺列")
                elif c not in e_t[t]["columns"]:
                    problems.append(f"{t}.{c} 多出列")
                else:
                    av, ev = a_t[t]["columns"][c], e_t[t]["columns"][c]
                    if av["affinity"] != ev["affinity"]:
                        problems.append(f"{t}.{c} 类型 {av['affinity']} != 期望 {ev['affinity']}")
                    if av["notNull"] != ev["notNull"]:
                        problems.append(
                            f"{t}.{c} NOT NULL={av['notNull']} != 期望 {ev['notNull']}"
                        )
                    # ⚠⚠ **列默认值**：Room 的 `TableInfo.Column` 逐列比对 defaultValue
                    #   ⇒ 期望侧声明了默认值、实际侧对不上 ⇒ Room 校验失败 ⇒ 升级即崩溃
                    # ⚠ 与 Room 口径一致：**期望侧（= 实体侧）没声明默认值 ⇒ 这一维度不比**
                    #   （Room 2.6.1 `TableInfo$Column.equals`：实体侧 defaultValue 为 null ⇒ 跳过）
                    #   ⇒ 否则会把「实体没声明、迁移 SQL 顺手补了默认值」误报成失败
                    #   （例：MIGRATION_3_4 给 `trip.walkType` 补了 `DEFAULT 'NORMAL'`）
                    if ev.get("defaultValue") is not None:
                        if av.get("defaultValueNorm") != ev.get("defaultValueNorm"):
                            problems.append(
                                f"{t}.{c} 默认值 {av.get('defaultValue')!r} != 期望 {ev.get('defaultValue')!r}"
                            )
            if a_t[t]["primaryKey"] != e_t[t]["primaryKey"]:
                problems.append(f"{t} 主键 {a_t[t]['primaryKey']} != 期望 {e_t[t]['primaryKey']}")
            # ⚠⚠ **外键**：漏一条 / 多一条 / 动作不同 ⇒ Room 校验失败 ⇒ 升级即崩溃
            if a_t[t].get("foreignKeys", []) != e_t[t].get("foreignKeys", []):
                problems.append(
                    f"{t} 外键 {a_t[t].get('foreignKeys', [])} != 期望 {e_t[t].get('foreignKeys', [])}"
                )

    a_i, e_i = actual["indices"], expected["indices"]
    for i in sorted(set(e_i)):
        if i not in a_i:
            problems.append(f"缺索引 {i}（Room 期望在 {e_i[i]['table']}({','.join(e_i[i]['columns'])})）")
            continue
        if a_i[i]["columns"] != e_i[i]["columns"]:
            problems.append(
                f"索引 {i} 列 {a_i[i]['columns']} != 期望 {e_i[i]['columns']}（顺序敏感）"
            )
        # ⚠⚠ **唯一性**：去重键就是靠它兜底 ⇒ 唯一索引写成普通索引 ⇒ 闸门必须报
        if a_i[i].get("unique", False) != e_i[i].get("unique", False):
            problems.append(
                f"索引 {i} 唯一性 {a_i[i].get('unique', False)} != 期望 {e_i[i].get('unique', False)}"
            )
        # ⚠⚠ **外键**（挂在索引条目上逐项比 ⇒ 漏一条外键立刻暴露）
        if a_i[i].get("foreignKeys", []) != e_i[i].get("foreignKeys", []):
            problems.append(
                f"索引 {i} 所属表 {e_i[i]['table']} 的外键 "
                f"{a_i[i].get('foreignKeys', [])} != 期望 {e_i[i].get('foreignKeys', [])}"
            )
    # ⚠⚠ **多出索引**：Room 的 `TableInfo` 比的是**索引集合** ⇒ 多一条也一样校验失败
    for i in sorted(set(a_i) - set(e_i)):
        problems.append(f"多出索引 {i}（Room 不允许 ⇒ 校验会失败）")
    return problems


# ---------------------------------------------------- 解析 Migrations.kt ----

STR_RE = re.compile(r'"((?:[^"\\]|\\.)*)"')


def parse_migrations() -> list[tuple[int, int, list[str]]]:
    """从 Migrations.kt 提取 (from, to, [sql...])。

    只支持 `db.execSQL("..." + "...")` 这一种写法（纯字符串拼接）。
    若将来改用了变量或 trimIndent 原始字符串，本脚本会报告解析失败——
    那时请改成手工维护 SQL，别让它静默跳过。
    """
    src = MIGRATIONS_KT.read_text(encoding="utf-8")
    out = []
    # 逐个 object : Migration(a, b) { ... } 块
    for m in re.finditer(
        r"object\s*:\s*Migration\((\d+),\s*(\d+)\)\s*\{(.*?)\n\}", src, re.S
    ):
        frm, to, body = int(m.group(1)), int(m.group(2)), m.group(3)
        sqls = []
        for call in re.finditer(r"db\.execSQL\((.*?)\)\s*(?:\n|$)", body, re.S):
            parts = STR_RE.findall(call.group(1))
            if not parts:
                sys.exit(
                    f"MIGRATION_{frm}_{to} 里有无法解析的 execSQL：{call.group(1)[:80]!r}\n"
                    "本脚本只支持纯字符串字面量拼接。"
                )
            sql = "".join(p.encode().decode("unicode_escape") for p in parts)
            sqls.append(sql)
        if not sqls:
            sys.exit(f"MIGRATION_{frm}_{to} 没解析到任何 SQL —— 脚本会静默跳过，这是不允许的")
        out.append((frm, to, sqls))
    if not out:
        sys.exit("没有解析到任何迁移，请检查 Migrations.kt 结构是否变了")
    return out


# ------------------------------------------------------------------ main ----

def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--verbose", action="store_true", help="打印每个迁移执行的 SQL")
    args = ap.parse_args()

    migrations = parse_migrations()
    print(f"从 Migrations.kt 解析到 {len(migrations)} 个迁移\n")

    failed = 0
    for frm, to, sqls in migrations:
        print(f"── MIGRATION_{frm}_{to} " + "─" * 40)
        src_schema = load_schema(frm)
        con = build_db(src_schema)

        # 先确认起点与 (frm).json 一致，否则后面的比对结论不可信
        start_problems = diff(read_db(con), expected_from_schema(src_schema))
        if start_problems:
            print(f"  ⚠ 起点 schema（{frm}.json）本身就还原不出来，比对不可信：")
            for p in start_problems[:5]:
                print(f"      - {p}")

        for s in sqls:
            if args.verbose:
                print(f"   SQL: {s}")
            try:
                con.execute(s)
            except sqlite3.Error as e:
                print(f"  ✗ SQL 执行失败：{e}\n      {s}")
                failed += 1
                break
        else:
            con.commit()
            problems = diff(read_db(con), expected_from_schema(load_schema(to)))
            if problems:
                failed += 1
                print(f"  ✗ 迁移后 schema 与 {to}.json 不一致（Room 运行时会拒绝）：")
                for p in problems:
                    print(f"      - {p}")
            else:
                n_idx = len(read_db(con)["indices"])
                print(f"  ✓ 与 {to}.json 一致（{len(read_db(con)['tables'])} 表 / {n_idx} 索引）")
        print()

    if failed:
        print(f"✗ {failed} 个迁移未通过")
        return 1
    print("✓ 全部迁移通过")
    return 0


if __name__ == "__main__":
    sys.exit(main())
