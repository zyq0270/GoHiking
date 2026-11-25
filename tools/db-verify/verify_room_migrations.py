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
DATABASE_KT = REPO / "core/database/src/main/kotlin/com/gohiking/core/database/GhDatabase.kt"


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
        raise ValueError(f"缺少 schema 文件：{p}（需要 exportSchema=true 构建一次才会生成）")
    try:
        return json.loads(p.read_text(encoding="utf-8"))["database"]
    except (KeyError, json.JSONDecodeError) as exc:
        raise ValueError(f"schema 文件无效：{p}: {exc}") from exc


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
        columns = fk.get("columns", [])
        referenced = fk.get("referencedColumns", [])
        if not columns or len(columns) != len(referenced):
            raise ValueError(f"{entity['tableName']} 的外键列数不匹配: {fk!r}")
        cols_sql = ",".join(f"`{c}`" for c in columns)
        refs_sql = ",".join(f"`{c}`" for c in referenced)
        cols.append(
            f"FOREIGN KEY({cols_sql}) REFERENCES `{fk['table']}`"
            f"({refs_sql}) ON UPDATE {fk['onUpdate']}"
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
    """按 Room 口径归一化默认值：仅去空白与包裹整个表达式的括号。

    不能去引号、统一大小写或把字符串数字转成数值，否则 `'UNKNOWN'`/`'unknown'`
    与 `'0'`/`0` 会被误判为相同，造成门禁假绿。
    """
    if value is None:
        return None
    v = str(value).strip()
    while v.startswith("(") and v.endswith(")"):
        depth = 0
        quote = None
        enclosed = True
        for index, ch in enumerate(v):
            if quote:
                if ch == quote:
                    quote = None
                continue
            if ch in ("'", '"'):
                quote = ch
            elif ch == "(":
                depth += 1
            elif ch == ")":
                depth -= 1
                if depth == 0 and index != len(v) - 1:
                    enclosed = False
                    break
        if not enclosed or depth != 0 or quote:
            break
        v = v[1:-1].strip()
    return v or None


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
        columns = fk.get("columns", [])
        referenced = fk.get("referencedColumns", [])
        if not columns or len(columns) != len(referenced):
            raise ValueError(f"{entity['tableName']} 的外键列数不匹配: {fk!r}")
        for col, ref in zip(columns, referenced):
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
        if a_i[i]["table"] != e_i[i]["table"]:
            problems.append(
                f"索引 {i} 所属表 {a_i[i]['table']} != 期望 {e_i[i]['table']}"
            )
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
MIGRATION_HEADER_RE = re.compile(
    r"\bval\s+(MIGRATION_\d+_\d+)\s*=\s*object\s*:\s*Migration"
    r"\(\s*(\d+)\s*,\s*(\d+)\s*\)\s*\{"
)


def kotlin_code_mask(source: str) -> str:
    """把注释/字符串/字符字面量换成等长空白，供括号与调用定位。"""
    chars = list(source)
    i = 0
    state = "code"
    depth = 0
    while i < len(source):
        ch = source[i]
        nxt = source[i + 1] if i + 1 < len(source) else ""
        if state == "line_comment":
            if ch == "\n":
                state = "code"
            else:
                chars[i] = " "
        elif state == "block_comment":
            if ch == "/" and nxt == "*":
                chars[i] = chars[i + 1] = " "
                depth += 1
                i += 1
            elif ch == "*" and nxt == "/":
                chars[i] = chars[i + 1] = " "
                depth -= 1
                i += 1
                if depth == 0:
                    state = "code"
            elif ch != "\n":
                chars[i] = " "
        elif state in ("string", "char"):
            if ch == "\\" and i + 1 < len(source):
                if source[i + 1] != "\n":
                    chars[i + 1] = " "
                chars[i] = " "
                i += 1
            elif (state == "string" and ch == '"') or (state == "char" and ch == "'"):
                chars[i] = " "
                state = "code"
            elif ch != "\n":
                chars[i] = " "
        elif state == "triple_string":
            if source.startswith('"""', i):
                chars[i:i + 3] = [" ", " ", " "]
                i += 2
                state = "code"
            elif ch != "\n":
                chars[i] = " "
        elif ch == "/" and nxt == "/":
            chars[i] = chars[i + 1] = " "
            i += 1
            state = "line_comment"
        elif ch == "/" and nxt == "*":
            chars[i] = chars[i + 1] = " "
            i += 1
            depth = 1
            state = "block_comment"
        elif source.startswith('"""', i):
            chars[i:i + 3] = [" ", " ", " "]
            i += 2
            state = "triple_string"
        elif ch == '"':
            chars[i] = " "
            state = "string"
        elif ch == "'":
            chars[i] = " "
            state = "char"
        i += 1
    return "".join(chars)


def matching_delimiter(masked: str, opening: int, left="(", right=")") -> int:
    """返回与 masked[opening] 配对的分隔符位置；注释/字符串已被抹空。"""
    depth = 0
    for index in range(opening, len(masked)):
        if masked[index] == left:
            depth += 1
        elif masked[index] == right:
            depth -= 1
            if depth == 0:
                return index
    raise ValueError("Kotlin 源码存在未闭合的 %s" % left)


def decode_kotlin_string(value: str) -> str:
    """解码普通 Kotlin 字符串转义，保留非 ASCII 字符（不用 unicode_escape）。"""
    escapes = {"b": "\b", "t": "\t", "n": "\n", "r": "\r", "f": "\f",
               "'": "'", '"': '"', "\\": "\\", "$": "$"}
    out = []
    i = 0
    while i < len(value):
        ch = value[i]
        if ch == "$":
            raise ValueError("不支持 Kotlin 字符串模板，请改为纯 SQL 字面量")
        if ch != "\\":
            out.append(ch)
            i += 1
            continue
        i += 1
        if i >= len(value):
            raise ValueError("Kotlin 字符串末尾存在孤立反斜杠")
        esc = value[i]
        if esc == "u":
            digits = value[i + 1:i + 5]
            if len(digits) != 4 or not re.fullmatch(r"[0-9A-Fa-f]{4}", digits):
                raise ValueError("Kotlin Unicode 转义无效")
            out.append(chr(int(digits, 16)))
            i += 5
        elif esc in escapes:
            out.append(escapes[esc])
            i += 1
        else:
            raise ValueError("不支持的 Kotlin 转义: \\%s" % esc)
    return "".join(out)


def skip_space_and_comments(expr: str, i: int) -> int:
    while i < len(expr):
        if expr[i].isspace():
            i += 1
        elif expr.startswith("//", i):
            end = expr.find("\n", i + 2)
            i = len(expr) if end < 0 else end + 1
        elif expr.startswith("/*", i):
            depth = 1
            i += 2
            while i < len(expr) and depth:
                if expr.startswith("/*", i):
                    depth += 1
                    i += 2
                elif expr.startswith("*/", i):
                    depth -= 1
                    i += 2
                else:
                    i += 1
            if depth:
                raise ValueError("execSQL 参数存在未闭合注释")
        else:
            break
    return i


def parse_sql_expression(expr: str) -> str:
    """只接受字符串字面量以 + 连接；变量/函数/原始字符串一律报错。"""
    parts = []
    i = 0
    expect_string = True
    while True:
        i = skip_space_and_comments(expr, i)
        if i < len(expr) and expr[i] == ",":  # Kotlin 尾随逗号
            i = skip_space_and_comments(expr, i + 1)
        if i == len(expr):
            break
        if expect_string:
            match = STR_RE.match(expr, i)
            if not match:
                raise ValueError("execSQL 只支持普通字符串字面量拼接: %r" % expr[i:i + 80])
            parts.append(decode_kotlin_string(match.group(1)))
            i = match.end()
            expect_string = False
        else:
            if expr[i] != "+":
                raise ValueError("execSQL 字符串之间必须用 + 连接: %r" % expr[i:i + 80])
            i += 1
            expect_string = True
    if expect_string or not parts:
        raise ValueError("execSQL 参数为空或缺少字符串字面量")
    return "".join(parts)


def database_version() -> int:
    masked = kotlin_code_mask(DATABASE_KT.read_text(encoding="utf-8"))
    match = re.search(r"\bversion\s*=\s*(\d+)", masked)
    if not match:
        raise ValueError("无法从 GhDatabase.kt 解析数据库 version")
    return int(match.group(1))


def parse_migrations(path=None, latest_version=None) -> list[tuple[int, int, list[str]]]:
    """提取并校验迁移对象、注册表和连续版本链，避免静默跳过。"""
    path = Path(path) if path is not None else MIGRATIONS_KT
    src = path.read_text(encoding="utf-8")
    masked = kotlin_code_mask(src)
    out = []
    names = []
    for header in MIGRATION_HEADER_RE.finditer(masked):
        opening = header.end() - 1
        closing = matching_delimiter(masked, opening, "{", "}")
        body = src[opening + 1:closing]
        body_mask = masked[opening + 1:closing]
        sqls = []
        for call in re.finditer(r"\bdb\s*\.\s*execSQL\s*\(", body_mask):
            arg_open = call.end() - 1
            arg_close = matching_delimiter(body_mask, arg_open)
            sqls.append(parse_sql_expression(body[arg_open + 1:arg_close]))
        db_methods = set(re.findall(r"\bdb\s*\.\s*(\w+)", body_mask))
        unsupported = db_methods - {"execSQL"}
        if unsupported:
            raise ValueError(f"{header.group(1)} 使用了不支持的 db 方法: {sorted(unsupported)}")
        if not sqls:
            raise ValueError(f"{header.group(1)} 没解析到任何 SQL，禁止静默跳过")
        names.append(header.group(1))
        out.append((int(header.group(2)), int(header.group(3)), sqls))
    if not out:
        raise ValueError("没有解析到任何迁移，请检查 Migrations.kt 结构是否变了")
    if len(names) != len(set(names)):
        raise ValueError("Migrations.kt 存在重复迁移对象")

    registry = re.search(
        r"\bval\s+MIGRATIONS\s*:\s*Array\s*<\s*Migration\s*>\s*=\s*arrayOf\s*\(",
        masked,
    )
    if not registry:
        raise ValueError("未找到 MIGRATIONS 注册表")
    reg_open = registry.end() - 1
    reg_close = matching_delimiter(masked, reg_open)
    registered = re.findall(r"\bMIGRATION_\d+_\d+\b", masked[reg_open + 1:reg_close])
    if len(registered) != len(set(registered)):
        raise ValueError("MIGRATIONS 注册表存在重复条目")
    if set(registered) != set(names):
        raise ValueError(f"MIGRATIONS 注册表与迁移对象不一致: 注册 {registered}, 对象 {names}")

    latest = database_version() if latest_version is None else latest_version
    expected = {(version, version + 1) for version in range(1, latest)}
    actual = {(frm, to) for frm, to, _ in out}
    if len(actual) != len(out):
        raise ValueError("存在重复的迁移版本对")
    if actual != expected:
        missing = sorted(expected - actual)
        extra = sorted(actual - expected)
        raise ValueError(f"迁移链不连续: 缺少 {missing}, 多出 {extra}, 最新版本 {latest}")
    return out


# ------------------------------------------------------------------ main ----

def main(argv=None) -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--verbose", action="store_true", help="打印每个迁移执行的 SQL")
    args = ap.parse_args(argv)

    try:
        migrations = parse_migrations()
    except (OSError, UnicodeError, ValueError) as exc:
        print(f"[ERROR] 迁移源码/schema 配置无效: {exc}", file=sys.stderr)
        return 2
    print(f"从 Migrations.kt 解析到 {len(migrations)} 个迁移\n")

    failed = 0
    for frm, to, sqls in migrations:
        print(f"── MIGRATION_{frm}_{to} " + "─" * 40)
        try:
            src_schema = load_schema(frm)
            con = build_db(src_schema)
            # 起点还原失败时后续结论不可信，必须阻断而不是只警告。
            start_problems = diff(read_db(con), expected_from_schema(src_schema))
        except (OSError, UnicodeError, ValueError, KeyError, sqlite3.Error) as exc:
            print(f"  ✗ 起点 schema（{frm}.json）还原失败：{exc}")
            failed += 1
            print()
            continue
        if start_problems:
            print(f"  ✗ 起点 schema（{frm}.json）本身就还原不出来，比对不可信：")
            for p in start_problems[:5]:
                print(f"      - {p}")
            failed += 1
            con.close()
            print()
            continue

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
            try:
                con.commit()
                problems = diff(read_db(con), expected_from_schema(load_schema(to)))
            except (OSError, UnicodeError, ValueError, KeyError, sqlite3.Error) as exc:
                print(f"  ✗ 无法校验目标 schema（{to}.json）：{exc}")
                failed += 1
            else:
                if problems:
                    failed += 1
                    print(f"  ✗ 迁移后 schema 与 {to}.json 不一致（Room 运行时会拒绝）：")
                    for p in problems:
                        print(f"      - {p}")
                else:
                    actual = read_db(con)
                    print(f"  ✓ 与 {to}.json 一致（{len(actual['tables'])} 表 / {len(actual['indices'])} 索引）")
        con.close()
        print()

    if failed:
        print(f"✗ {failed} 个迁移未通过")
        return 1
    print("✓ 全部迁移通过")
    return 0


if __name__ == "__main__":
    sys.exit(main())
