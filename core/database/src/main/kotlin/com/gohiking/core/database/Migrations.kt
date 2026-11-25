package com.gohiking.core.database

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

/**
 * 迁移注册表（DEV §3.1）。每个迁移必须同时配一个 MigrationTestHelper 测试
 *（旧 schema JSON 建库 → 迁移 → 断言数据不丢）。
 *
 * 注：minSdk 26 自带 SQLite 3.19，**不支持** ALTER TABLE ... RENAME COLUMN，
 * 因此改列的可空性必须走「建新表 → 抄数据 → 删旧表 → 改名」四步。
 */

/**
 * H-06：planned_route.totalAscent/totalDescent 与 planned_leg.ascent/descent/difficulty
 * 改为可空 —— 高程不可用或难度未知时必须存 null 而不是 0 / "MODERATE"（PRD「绝不编造」）。
 */
val MIGRATION_1_2 = object : Migration(1, 2) {
    override fun migrate(db: SupportSQLiteDatabase) {
        // DROP parent 会触发子表 CASCADE，因此先把 legs 和途经点备份到无外键的临时表。
        db.execSQL(
            "CREATE TABLE `planned_waypoint_backup` (" +
                "`id` TEXT NOT NULL, `legId` TEXT NOT NULL, `orderIndex` INTEGER NOT NULL, " +
                "`latitude` REAL NOT NULL, `longitude` REAL NOT NULL, `name` TEXT, `source` TEXT NOT NULL, " +
                "PRIMARY KEY(`id`))",
        )
        db.execSQL(
            "INSERT INTO `planned_waypoint_backup` " +
                "(`id`,`legId`,`orderIndex`,`latitude`,`longitude`,`name`,`source`) " +
                "SELECT `id`,`legId`,`orderIndex`,`latitude`,`longitude`,`name`,`source` " +
                "FROM `planned_waypoint`",
        )
        db.execSQL(
            "CREATE TABLE `planned_leg_backup` (" +
                "`id` TEXT NOT NULL, `plannedRouteId` TEXT NOT NULL, `legType` TEXT NOT NULL, " +
                "`distanceM` REAL NOT NULL, `ascentM` REAL, `descentM` REAL, `estimatedMin` INTEGER, " +
                "`difficulty` TEXT, `polylineJson` TEXT NOT NULL, PRIMARY KEY(`id`))",
        )
        db.execSQL(
            "INSERT INTO `planned_leg_backup` " +
                "(`id`,`plannedRouteId`,`legType`,`distanceM`,`ascentM`,`descentM`,`estimatedMin`," +
                    "`difficulty`,`polylineJson`) " +
                "SELECT `id`,`plannedRouteId`,`legType`,`distanceM`,`ascentM`,`descentM`,`estimatedMin`," +
                    "`difficulty`,`polylineJson` " +
                "FROM `planned_leg`",
        )
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS `planned_route_new` (" +
                "`id` TEXT NOT NULL, `name` TEXT NOT NULL, `note` TEXT, `source` TEXT NOT NULL, " +
                "`createdAt` INTEGER NOT NULL, `totalDistanceM` REAL NOT NULL, " +
                "`totalAscentM` REAL, `totalDescentM` REAL, PRIMARY KEY(`id`))",
        )
        db.execSQL(
            "INSERT INTO `planned_route_new` " +
                "(`id`,`name`,`note`,`source`,`createdAt`,`totalDistanceM`,`totalAscentM`,`totalDescentM`) " +
                "SELECT `id`,`name`,`note`,`source`,`createdAt`,`totalDistanceM`,`totalAscentM`,`totalDescentM` " +
                "FROM `planned_route`",
        )
        db.execSQL("DROP TABLE `planned_waypoint`")
        db.execSQL("DROP TABLE `planned_leg`")
        db.execSQL("DROP TABLE `planned_route`")
        db.execSQL("ALTER TABLE `planned_route_new` RENAME TO `planned_route`")
        db.execSQL(
            "CREATE TABLE `planned_leg_new` (" +
                "`id` TEXT NOT NULL, `plannedRouteId` TEXT NOT NULL, `legType` TEXT NOT NULL, " +
                "`distanceM` REAL NOT NULL, `ascentM` REAL, `descentM` REAL, `estimatedMin` INTEGER, " +
                "`difficulty` TEXT, `polylineJson` TEXT NOT NULL, PRIMARY KEY(`id`), " +
                "FOREIGN KEY(`plannedRouteId`) REFERENCES `planned_route`(`id`) " +
                "ON UPDATE NO ACTION ON DELETE CASCADE)",
        )
        db.execSQL(
            "INSERT INTO `planned_leg_new` " +
                "(`id`,`plannedRouteId`,`legType`,`distanceM`,`ascentM`,`descentM`,`estimatedMin`," +
                    "`difficulty`,`polylineJson`) " +
                "SELECT `id`,`plannedRouteId`,`legType`,`distanceM`,`ascentM`,`descentM`,`estimatedMin`," +
                    "`difficulty`,`polylineJson` " +
                "FROM `planned_leg_backup`",
        )
        db.execSQL("ALTER TABLE `planned_leg_new` RENAME TO `planned_leg`")
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_planned_leg_plannedRouteId` ON `planned_leg` (`plannedRouteId`)")
        db.execSQL(
            "CREATE TABLE `planned_waypoint` (" +
                "`id` TEXT NOT NULL, `legId` TEXT NOT NULL, `orderIndex` INTEGER NOT NULL, " +
                "`latitude` REAL NOT NULL, `longitude` REAL NOT NULL, `name` TEXT, `source` TEXT NOT NULL, " +
                "PRIMARY KEY(`id`), FOREIGN KEY(`legId`) REFERENCES `planned_leg`(`id`) " +
                "ON UPDATE NO ACTION ON DELETE CASCADE)",
        )
        db.execSQL(
            "INSERT INTO `planned_waypoint` " +
                "(`id`,`legId`,`orderIndex`,`latitude`,`longitude`,`name`,`source`) " +
                "SELECT `id`,`legId`,`orderIndex`,`latitude`,`longitude`,`name`,`source` " +
                "FROM `planned_waypoint_backup`",
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_planned_waypoint_legId` ON `planned_waypoint` (`legId`)")
        db.execSQL("DROP TABLE `planned_leg_backup`")
        db.execSQL("DROP TABLE `planned_waypoint_backup`")
    }
}

/**
 * N-34：trip 表此前**一个索引都没有**（除主键）。历史列表 `ORDER BY startTime DESC`、
 * 汇总统计 `WHERE status='FINISHED'`、导入查重 `WHERE name=? AND startTime=?`
 * 全部走全表扫描；行程攒到几千条后首页与统计会明显变慢。
 * 只加索引不改列，因此是纯 CREATE INDEX，不需要重建表。
 */
val MIGRATION_2_3 = object : Migration(2, 3) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_trip_startTime` ON `trip` (`startTime`)")
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_trip_status_startTime` ON `trip` (`status`, `startTime`)")
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_trip_name_startTime` ON `trip` (`name`, `startTime`)")
    }
}

/**
 * 盲步功能（盲步 F-BLIND-16）：
 * - trip 表增 walkType 列，区分普通记录与盲步记录（历史页可筛选，F-BLIND-18）
 * - 新建 blind_walk 表，承载盲步的目标与揭晓信息
 * - 增 (walkType, startTime) 索引，让「按类型筛选 + 按时间排序」同走一个索引
 *
 * ⚠ 迁移只做「加列 + 建表 + 加索引」，不动任何既有列的类型与可空性。
 * ⚠ 加列带 DEFAULT 'NORMAL'，既有记录迁移后一律为普通记录。
 * ⚠ 2026-11-16 补：`blind_walk` 的索引此前**漏建**（只建了表），
 *   而 Room 的迁移校验（runMigrationsAndValidate / 运行时 onValidateSchema）会**逐项比对索引** ⇒
 *   从 v3 升级上来的库在 v4 校验时抛 "Migration didn't properly handle"（升级即崩溃）。
 *   这里补上（IF NOT EXISTS 幂等，对已升级的老库无副作用）。
 */
val MIGRATION_3_4 = object : Migration(3, 4) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE `trip` ADD COLUMN `walkType` TEXT NOT NULL DEFAULT 'NORMAL'")
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS `blind_walk` (" +
                "`tripId` TEXT NOT NULL, " +
                "`targetLat` REAL NOT NULL, `targetLng` REAL NOT NULL, " +
                "`targetLabel` TEXT, `targetKind` TEXT NOT NULL, " +
                "`startLat` REAL NOT NULL, `startLng` REAL NOT NULL, " +
                "`plannedDistM` REAL NOT NULL, `plannedPathM` REAL, " +
                "`seed` INTEGER NOT NULL, `mode` TEXT NOT NULL, " +
                "`createdAt` INTEGER NOT NULL, `revealedAt` INTEGER, " +
                "PRIMARY KEY(`tripId`), " +
                "FOREIGN KEY(`tripId`) REFERENCES `trip`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE)",
        )
        db.execSQL(
            "CREATE INDEX IF NOT EXISTS `index_trip_walkType_startTime` ON `trip` (`walkType`, `startTime`)",
        )
        db.execSQL(
            "CREATE INDEX IF NOT EXISTS `index_blind_walk_tripId` ON `blind_walk` (`tripId`)",
        )
    }
}

/**
 * 盲步崩溃恢复（盲步 F-BLIND-17）：recording_state 增两列。
 * - `blindContextJson`：盲步目标上下文（目标坐标 / 起点 / 种子 / 模式）
 *   → 记录中杀进程后恢复，**目标点不变**（A-10）；
 * - `blindSpokenMarksJson`：播报基准（200m / 50m / 已到达 / 上次方向播报）
 *   → 恢复后**不重复播报**已播过的节点（A-10）。
 *
 * ⚠ 只加可空列，不动任何既有列的类型与可空性；普通记录写入 null。
 */
val MIGRATION_4_5 = object : Migration(4, 5) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE `recording_state` ADD COLUMN `blindContextJson` TEXT")
        db.execSQL("ALTER TABLE `recording_state` ADD COLUMN `blindSpokenMarksJson` TEXT")
    }
}

/**
 * 媒体索引可信度标记（MIGRATION_5_6，Room v5 → v6）：
 * - `media_index` 增 `scanTrusted` 列：**本次扫描是否持有 ACCESS_MEDIA_LOCATION 权限**。
 *
 * 背景（2026-11-10 真机反馈）：Android 10+ 未授 `ACCESS_MEDIA_LOCATION` 时系统会
 * **隐藏**照片里的位置。此时扫出来的「这���照片没有位置」是**不可信的结论**，
 * 而旧版增量扫描只看 `dateModifiedMs` → 授权之后再扫也永远跳过这些行 →
 * 用户明明每张照片都有 GPS，照片地图却一直显示「未找到带位置信息的照片或视频」。
 *
 * 迁移策略：旧行一律置 `0`（不可信）→ 升级后第一次扫描会全量重读 EXIF，
 * 把当初缓存下来的空位置一次性修正。
 *
 * ⚠ 只加一列，不动任何既有列的类型与可空性；`media_index` 是**可重建的缓存**
 * （数据源是 MediaStore），即便迁移出错，用户重新授权 + 重扫也能自愈。
 */
val MIGRATION_5_6 = object : Migration(5, 6) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE `media_index` ADD COLUMN `scanTrusted` INTEGER NOT NULL DEFAULT 0")
    }
}

/**
 * 健康数据落到「运动记录」（MIGRATION_6_7，Room v6 → v7；DEV §9.3 D-78）：
 * - 新建 health_sample 表：一条样本一行（FK → trip，CASCADE ⇒ 行程删除样本自动跟随）；
 * - 建两条索引：按行程取样本（tripId）与按时间轴排序（tripId + timestamp）。
 *
 * ⚠ trip 表**不加列** ⇒ 详情页的汇总（平均/最高/最低）在**查询时聚合**（HealthSampleDao.summaryOf）。
 * ⚠ 迁移只做「建表 + 建索引」，不动任何既有表；旧记录迁移后没有健康样本（详情页整块不显示）。
 * ⚠ 列名/类型/外键必须与 Room 生成的 7.json 逐字一致，否则运行时抛
 *   "Migration didn't properly handle ..."（tools/db-verify/verify_room_migrations.py 会复现这条校验）。
 */
val MIGRATION_6_7 = object : Migration(6, 7) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS `health_sample` (" +
                "`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                "`tripId` TEXT NOT NULL, `capability` TEXT NOT NULL, " +
                "`timestamp` INTEGER NOT NULL, `value` REAL NOT NULL, " +
                "FOREIGN KEY(`tripId`) REFERENCES `trip`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE)",
        )
        db.execSQL(
            "CREATE INDEX IF NOT EXISTS `index_health_sample_tripId` ON `health_sample` (`tripId`)",
        )
        db.execSQL(
            "CREATE INDEX IF NOT EXISTS `index_health_sample_tripId_timestamp` " +
                "ON `health_sample` (`tripId`, `timestamp`)",
        )
    }
}

/**
 * 健康样本补「来源」两列 + `tripId` 改可空（MIGRATION_7_8，Room v7 → v8；PRD `F-WEAR-25` / `F-WEAR-35`）：
 * - `sourceId` TEXT NOT NULL DEFAULT 'unknown'：**稳定**来源标识（不含 MAC / 序列号），
 *   无来源时写哨兵 "unknown"；
 * - `sourceName` TEXT：来源显示名**快照**（可空）；
 * - `tripId` 由 **NOT NULL 改为可空** ⇒ null = **常态采集样本**（不挂行程；PRD `F-WEAR-35`）。
 *
 * ## ⚠ 为什么必须**重建表**（而不是 ADD COLUMN）
 *
 * SQLite **不能**用 `ALTER TABLE` 去掉列的 NOT NULL（minSdk 26 = SQLite 3.19，连 `RENAME COLUMN` 都没有）
 * ⇒ 改可空性只能走「建新表 → 抄数据 → 删旧表 → 改名」四步（同本文件 MIGRATION_1_2 的做法）。
 * ⚠ 重建时**逐字照抄** Room 会生成的表结构（列名 / 类型 / NOT NULL / DEFAULT / 外键），
 * 否则 Room 的迁移校验（逐列比对）判定失败 ⇒ 运行时抛 "Migration didn't properly handle ..."（升级即崩溃）。
 *
 * ## ⚠ 旧行的来源**不编造**
 *
 * v7 的样本**本来就没有来源**（来源列是这一版才加的）⇒ 迁移时 `sourceId` 一律写哨兵 `'unknown'`、
 * `sourceName` 留 null ⇒ 历史样本显示为「来源未知」，**不倒推**一个设备名上去。
 *
 * ## ⚠ 可空 `tripId` 与外键的关系
 *
 * **可空列不参与外键检查**（SQLite：NULL 不等于任何值 ⇒ 外键匹配不上 ⇒ 不检查）
 * ⇒ 删行程**不会**动到 `tripId IS NULL` 的常态样本；行程自己的样本仍被 CASCADE 删除。
 */
val MIGRATION_7_8 = object : Migration(7, 8) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS `health_sample_new` (" +
                "`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                "`tripId` TEXT, `capability` TEXT NOT NULL, " +
                "`timestamp` INTEGER NOT NULL, `value` REAL NOT NULL, " +
                "`sourceId` TEXT NOT NULL DEFAULT 'unknown', `sourceName` TEXT, " +
                "FOREIGN KEY(`tripId`) REFERENCES `trip`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE)",
        )
        db.execSQL(
            "INSERT INTO `health_sample_new` " +
                "(`id`,`tripId`,`capability`,`timestamp`,`value`,`sourceId`,`sourceName`) " +
                "SELECT `id`,`tripId`,`capability`,`timestamp`,`value`,'unknown',NULL " +
                "FROM `health_sample`",
        )
        db.execSQL("DROP TABLE `health_sample`")
        db.execSQL("ALTER TABLE `health_sample_new` RENAME TO `health_sample`")
        db.execSQL(
            "CREATE INDEX IF NOT EXISTS `index_health_sample_tripId` ON `health_sample` (`tripId`)",
        )
        db.execSQL(
            "CREATE INDEX IF NOT EXISTS `index_health_sample_tripId_timestamp` " +
                "ON `health_sample` (`tripId`, `timestamp`)",
        )
        db.execSQL(
            "CREATE INDEX IF NOT EXISTS `index_health_sample_tripId_capability_sourceId` " +
                "ON `health_sample` (`tripId`, `capability`, `sourceId`)",
        )
    }
}

/**
 * 健康样本补**聚合窗口五列**（MIGRATION_8_9，Room v8 → v9；PRD `F-WEAR-42`「落库只存聚合行」的前置）：
 * - `windowStartMs` INTEGER：聚合窗口起点（墙钟对齐）；
 * - `windowEndMs` INTEGER：聚合窗口终点（= 起点 + 窗口长度）；
 * - `minValue` REAL：窗口内最低值（**仅均值窗口有意义**；其它为 null）；
 * - `maxValue` REAL：窗口内最高值（**仅均值窗口有意义**；其它为 null）；
 * - `sampleCount` INTEGER：窗口内参与聚合的样本条数。
 *
 * ## ⚠ 语义：null = **原始样本行**
 *
 * 五个列**全部可空** ⇒ 旧行（v8 写的原始样本）迁移后这五列一律为 null
 * ⇒ 「窗口列为 null」即「这一行不是聚合行」⇒ **不需要**额外的标记列。
 *
 * ## ⚠ 只加可空列 ⇒ **不重建表**
 *
 * 五个新列都可空 ⇒ SQLite 的 `ALTER TABLE ... ADD COLUMN` 足够
 * ⇒ 不走「建新表 → 抄数据 → 删旧表 → 改名」四步 ⇒ **既不丢索引也不丢行**
 * （重建表要重��三条索引，索引名/顺序写错一个字符 ⇒ Room 校验失败 ⇒ 升级即崩溃）。
 *
 * ⚠ 列类型必须与 Room 导出的 9.json **affinity 逐字一致**：
 * Kotlin `Long?` → INTEGER、`Double?` → REAL、`Int?` → INTEGER。
 */
val MIGRATION_8_9 = object : Migration(8, 9) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE `health_sample` ADD COLUMN `windowStartMs` INTEGER")
        db.execSQL("ALTER TABLE `health_sample` ADD COLUMN `windowEndMs` INTEGER")
        db.execSQL("ALTER TABLE `health_sample` ADD COLUMN `minValue` REAL")
        db.execSQL("ALTER TABLE `health_sample` ADD COLUMN `maxValue` REAL")
        db.execSQL("ALTER TABLE `health_sample` ADD COLUMN `sampleCount` INTEGER")
    }
}

/**
 * **睡眠两表**（MIGRATION_9_10，Room v9 → v10；PRD `F-WEAR-44` ㉔）：
 * - 新建 `sleep_night` 表：一夜一行（**起始日** + 入睡/醒来 + 总时长 + **时区偏移** + 夜级来源）；
 * - 新建 `sleep_segment` 表：一段一行（FK → `sleep_night`，`ON DELETE CASCADE`）；
 * - 建三条 `sleep_night` 索引：按**起始日**、**去重键（来源, 首段起点）——唯一**、按**入睡时刻**；
 *   外加一条 `sleep_segment` 索引（按夜查段）。
 *
 * ## ⭐⭐ 去重键 = **(来源, 本夜首段起点)**（⚠ **不是**「(归属日, 来源)」）
 *
 * ⚠⚠ **为什么**：一天可以睡多次（夜里 23:10 → 07:05 一觉，**白天 13:00 → 14:30 又补一觉**）
 *   ⇒ 旧键 `(localDateEpochDay, sourceId)` 断言「**一源一天只可能有一夜**」
 *   ⇒ ⇒ **同一天的第二觉会被整段吞掉（数据丢失）**
 *   ⇒ ⇒ 改成 `(sourceId, fallAsleepAtMs)` ⇒ 「同一觉」被认成同一行（⇒ 走**替换**语义），
 *   而「同一天的另一觉」**各存各的**（⇒ 不丢）。
 *
 * ## ⭐ 为什么 `fallAsleepAtMs` / `wakeUpAtMs` 是 **NOT NULL**
 *
 * - 「一夜」的定义就是「**至少一个合法分段**」⇒ ⇒ 一夜**必有**首段起点与末段终点
 *   ⇒ ⇒ 「没有分段」这件事**根本不该落到夜行上**（⚠ 那是**死行**：区间读法永远读不到它）
 *   ⇒ ⇒ 由仓储层**直接不落库**（见 `SleepRepositoryImpl.persist`）；
 * - ⚠ **绝不许写 0 冒充**（0 = 1970-01-01 ⇒ 那一晚的时间全错 ⇒ **编数据**）。
 *
 * ## ⚠ 为什么睡眠**必须**独立开表（而不是塞进 `health_sample`）
 *
 * - `health_sample` 的形状是「**能力 + 窗口 + 标量值**（`value: Double`，**非空**）+ **行级**来源」
 *   ⇒ **装不下「一夜多段」**；
 * - 睡眠属 `MetricFamily.DEVICE_PROPERTY` ⇒ 现有落库出口
 *   （`HealthArbitrationSession.toHealthSamples()`）会把它**整批丢掉**
 *   ⇒ ⇒ 睡眠必须走**独立通道**（本表就是那个通道的落点）。
 *
 * ## ⚠⚠ 列定义 / 索引 / 外键必须与 Room 导出的 **10.json** 逐字一致
 *
 * Room 的迁移校验（`runMigrationsAndValidate` / 运行期 `onValidateSchema`）会**逐列比对**
 * 类型 / 可空性 / 默认值 / 主键 / 索引（**名、列序、唯一性**）/ 外键
 * ⇒ 差一个字符 ⇒ 运行期抛 "Migration didn't properly handle ..."（**升级即崩溃**）。
 * ⚠ 本段 SQL 是**照着 10.json 里的 `createSql` / `indices[].createSql` 抄的**（不是凭记忆写的）。
 * ⚠⚠ `GhDatabase` **没有** `fallbackToDestructiveMigration` ⇒ 形状不对 = **崩溃**，不是清库。
 *
 * ## ⚠ v10 **尚未发布** ⇒ 形状可以直接改
 *
 * 本迁移是从 v9（**没有睡眠表**）**建表** ⇒ ⇒ 新形状只是「建出来的形状」
 * ⇒ ⇒ **不需要**任何数据搬迁（⚠ 也**不需要**升 v11）。
 *
 * ## ⚠ `stage` **可空且无默认值**（红线：不编数据）
 *
 * 表侧（华为表）**拿不到阶段** ⇒ 落库写 NULL ⇒ 「NULL = 没有阶段信息」。
 * ⚠ **绝不许**给 `stage` 设默认值（例如默认填「浅睡」⇒ 那是在编数据）。
 */
val MIGRATION_9_10 = object : Migration(9, 10) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS `sleep_night` (" +
                "`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                "`localDateEpochDay` INTEGER NOT NULL, `fallAsleepAtMs` INTEGER NOT NULL, " +
                "`wakeUpAtMs` INTEGER NOT NULL, " +
                "`totalSleepMs` INTEGER NOT NULL, `tzOffsetMinutes` INTEGER NOT NULL, " +
                "`sourceId` TEXT NOT NULL, `sourceName` TEXT, `updatedAtMs` INTEGER NOT NULL)",
        )
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS `sleep_segment` (" +
                "`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                "`nightId` INTEGER NOT NULL, `startMs` INTEGER NOT NULL, `endMs` INTEGER NOT NULL, " +
                "`durationMs` INTEGER NOT NULL, `stage` TEXT, " +
                "FOREIGN KEY(`nightId`) REFERENCES `sleep_night`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )",
        )
        // ⚠ 按**起始日**粗筛（历史列表 / 日历）
        db.execSQL(
            "CREATE INDEX IF NOT EXISTS `index_sleep_night_localDateEpochDay` " +
                "ON `sleep_night` (`localDateEpochDay`)",
        )
        // ⚠⚠ **去重键**：来源 + 本夜首段起点 ⇒ 唯一索引兜底（重复写会撞键 ⇒ 逼调用方走「替换」语义）
        // ⚠⚠ 旧的 `(localDateEpochDay, sourceId)` 唯一键**不要**建：
        //   它会把「同一天的第二觉（补觉）」整段吞掉 ⇒ 数据丢失
        db.execSQL(
            "CREATE UNIQUE INDEX IF NOT EXISTS `index_sleep_night_sourceId_fallAsleepAtMs` " +
                "ON `sleep_night` (`sourceId`, `fallAsleepAtMs`)",
        )
        // ⚠ 按入睡时刻取夜（区间 / 窗口读法的主力索引）
        db.execSQL(
            "CREATE INDEX IF NOT EXISTS `index_sleep_night_fallAsleepAtMs` " +
                "ON `sleep_night` (`fallAsleepAtMs`)",
        )
        db.execSQL(
            "CREATE INDEX IF NOT EXISTS `index_sleep_segment_nightId` ON `sleep_segment` (`nightId`)",
        )
    }
}

/**
 * **窗口行去重键的唯一索引**（MIGRATION_10_11，Room v10 → v11；审查修复：STD-6-02）：
 * - `health_sample` 加**唯一索引** `(capability, sourceId, windowStartMs)`；
 * - 迁移前先**清掉重复的窗口行**（保留最早落库的那条）。
 *
 * ## ⭐ 为什么要有这条唯一索引（落库去重的**数据库级兜底**）
 *
 * ⚠⚠ 原来的常态落库是「**先 `existsWindowAt` 后 `insert`**」——**非原子两步**
 *   ⇒ 「查」与「插」之间有**窗口期** ⇒ 中途失败留**半截数据**
 *   ⇒ 两轮并发时**同一窗口可能重复落**
 *   ⇒ 与 PRD `F-WEAR-42` ⑤「同一窗口第二次来时照样命中 ⇒ **不重复落**」的保证有缝隙。
 * ⇒ ⇒ 写入改成**单条语句**的 `INSERT OR IGNORE` ⇒ 幂等由**这条唯一索引**兜底
 *   ⇒ **原子**（单语句）+ **幂等**（撞键不写）⇒ 竞态窗口**消失**。
 *
 * ⚠ **去重键 = (能力, 来源, 窗口起点)**，与 [HealthSampleDao.existsWindowAt] 同一口径
 *   ⇒ **老原始行不挡路**（`windowStartMs IS NULL` ⇒ SQLite 的唯一索引视 NULL 互不相等
 *   ⇒ 原始行之间**互不冲突**、也**撞不了**窗口行的键）。
 *
 * ## ⚠⚠ 为什么迁移里要先**清重复行**（否则升级即崩溃）
 *
 * ⚠ 老库的落库是「先查后插」⇒ **可能已经留下同窗口的重复行**
 *   ⇒ 直接建唯一索引会**失败**（`UNIQUE constraint failed`）⇒ **升级即崩溃**
 *   （本库**没有** `fallbackToDestructiveMigration` ⇒ 崩溃，不是清库）。
 * ⇒ ⇒ 先删重复行：**每组保留 `id` 最小的那条**（= **最早落库**的那条 ⇒ 与
 *   「同一窗口以**先落**的为准」的去重语义一致）⇒ 其余删掉。
 *
 * ⚠ **删的行是「纯重复」**（同一能力 + 同一来源 + 同一窗口）⇒ 删掉不丢独立信息。
 * ⚠ **原始行（`windowStartMs IS NULL`）一律不动**（它们不参与去重、也不撞键）。
 *
 * ## ⚠ 索引名 / 列序必须与 Room 导出的 **11.json** 逐字一致
 *
 * Room 的迁移校验（`runMigrationsAndValidate` / 运行期 `onValidateSchema`）会**逐项比对**
 * 索引（**名、列序、唯一性**）⇒ 差一个字符 ⇒ 运行期抛 "Migration didn't properly handle ..."
 * （**升级即崩溃**）。索引名 = `index_health_sample_capability_sourceId_windowStartMs`。
 *
 * ## ⚠ 中间表用 **TEMP 表**
 *
 * ⚠ `DELETE` 的子查询若读的是**正在被改的同一张表**，SQLite 的行为**未定义**
 *   ⇒ ⇒ 先把「要保留的行 id」落进一张 **TEMP 表** ⇒ 再按 TEMP 表删 ⇒ 语义确定。
 *
 * ## ⚠⚠⚠ 本迁移的形状**不可再改**（审查修复：D-147 换索引只能走 **v12**）
 *
 * ⚠ **v11 可能已经装到真机上**（`GhDatabase` 的 KDoc 记着「v9 也已发布」，
 *   真机调试装过 v9/v10/v11 的库）⇒ 改写本迁移 ⇒ **那些库不会重跑它**
 *   ⇒ ⇒ Room 开库时的**索引集合校验**失败 ⇒ 运行期抛
 *   "Migration didn't properly handle ..." ⇒ **App 启动即崩溃**；
 *   ⇒ 而且 **11.json 是历史 schema 产物**（Room 只生成当前版本的）
 *   ⇒ 改写后**无法再正确生成** ⇒ ⇒ **换索引必须新开版本** ⇒ 见 [MIGRATION_11_12]。
 *
 * ## ⚠⚠ **已知遗留：跨行程的同窗口行在 v11 那一步被删掉了**（不可回溯）
 *
 * ⚠ 本迁移的清重复**跨 `tripId`** 分组 ⇒ 升到 v11 的设备上
 *   **另一条行程的同窗口行已经丢了** ⇒ v12 修不了（数据已删）⇒ 只能保证**此后不再丢**。
 *   ⇒ ⚠ 升级前请**备份**（数据属于用户，PRD 9.5）。
 */
val MIGRATION_10_11 = object : Migration(10, 11) {
    override fun migrate(db: SupportSQLiteDatabase) {
        // ① 先把**重复的窗口行**清掉（每组保留 id 最小的那条 = 最早落库的那条）
        db.execSQL(
            "CREATE TEMP TABLE `_gh_window_row_keep` (" +
                "`id` INTEGER PRIMARY KEY, " +
                "`capability` TEXT NOT NULL, " +
                "`sourceId` TEXT NOT NULL, " +
                "`windowStartMs` INTEGER NOT NULL, " +
                "UNIQUE (`capability`, `sourceId`, `windowStartMs`)" +
                ")",
        )
        // ⚠ `INSERT OR IGNORE` + 组内 UNIQUE + `ORDER BY id ASC` ⇒ 每组只留最早的那条
        db.execSQL(
            "INSERT OR IGNORE INTO `_gh_window_row_keep` " +
                "(`id`, `capability`, `sourceId`, `windowStartMs`) " +
                "SELECT `id`, `capability`, `sourceId`, `windowStartMs` FROM `health_sample` " +
                "WHERE `windowStartMs` IS NOT NULL ORDER BY `id` ASC",
        )
        db.execSQL(
            "DELETE FROM `health_sample` WHERE `windowStartMs` IS NOT NULL AND `id` NOT IN " +
                "(SELECT `id` FROM `_gh_window_row_keep`)",
        )
        db.execSQL("DROP TABLE `_gh_window_row_keep`")
        // ② 建**唯一索引**（去重键 = 能力 + 来源 + 窗口起点）⇒ 幂等落库的数据库级兜底
        db.execSQL(
            "CREATE UNIQUE INDEX IF NOT EXISTS " +
                "`index_health_sample_capability_sourceId_windowStartMs` " +
                "ON `health_sample` (`capability`, `sourceId`, `windowStartMs`)",
        )
    }
}

/**
 * **窗口行去重键换成「含归属域」的版本**（MIGRATION_11_12，Room v11 → v12；审查修复：**D-147**）：
 * - 删掉**旧的全局唯一索引** `(capability, sourceId, windowStartMs)`；
 * - 建**新的唯一索引** `(tripId, capability, sourceId, windowStartMs)`。
 *
 * ## ⚠⚠ 为什么单独开一个版本（而不是改写 v11）
 *
 * ⚠ **v11 的形状可能已经装到真机上** ⇒ 改写 v11 ⇒ **那些库不会重跑迁移**
 *   ⇒ ⇒ Room 开库时的**索引集合校验**失败 ⇒ 运行期抛
 *   "Migration didn't properly handle ..." ⇒ **App 启动即崩溃**；
 *   ⇒ 而且 **11.json 是历史 schema 产物**（Room 只生成当前版本的）⇒ 改写后无法再正确生成
 *   ⇒ ⇒ **换索引必须新开版本**。
 *
 * ## ⚠⚠ 为什么**不需要**再清一次重复行
 *
 * ⚠ 老 v11 的唯一索引 `(capability, sourceId, windowStartMs)` 是**全局**的
 *   ⇒ 库里**不可能**有两行同 (能力, 来源, 窗口起点) ⇒ 新索引的键更细
 *   ⇒ ⇒ **建新索引必然成功** ⇒ 不需要清重复。
 * ⚠ 原始行（`windowStartMs IS NULL`）不参与任何唯一约束 ⇒ 不受影响。
 *
 * ## ⚠⚠ 换索引之后，两个域**互不挡路**（这才是本迁移的目的）
 *
 * ⚠ 旧键**不含归属域** ⇒ 记录期 1 分钟窗口与常态 30 分钟窗口在 **:00/:30 起点相同**、
 *   来源串也相同 ⇒ 常态那半小时的聚合行被**静默丢弃**；
 *   导入「保留两份」时只换 `tripId` ⇒ 副本整份健康数据撞键被**静默丢弃**。
 *   ⇒ ⇒ 新键带 `tripId` ⇒ **行程行 / 常态行各自去重、互不挡路**。
 *
 * ## ⚠ 索引名 / 列序必须与 Room 导出的 **12.json** 逐字一致
 *
 * Room 的迁移校验会**逐项比对**索引（**名、列序、唯一性**）⇒ 差一个字符 ⇒ 升级即崩溃。
 */
val MIGRATION_11_12 = object : Migration(11, 12) {
    override fun migrate(db: SupportSQLiteDatabase) {
        // ① 删掉**旧的全局唯一索引**（去重键不含归属域 ⇒ 跨域互相挡路 ⇒ 静默丢数据）
        db.execSQL("DROP INDEX IF EXISTS `index_health_sample_capability_sourceId_windowStartMs`")
        // ② 建**新的唯一索引**（键含归属域 `tripId`）⇒ 行程行 / 常态行各自去重、互不挡路
        db.execSQL(
            "CREATE UNIQUE INDEX IF NOT EXISTS " +
                "`index_health_sample_tripId_capability_sourceId_windowStartMs` " +
                "ON `health_sample` (`tripId`, `capability`, `sourceId`, `windowStartMs`)",
        )
    }
}

/**
 * **v12 → v13：崩溃恢复快照补齐汇总极值**（审查修复）。
 *
 * ## 问题
 *
 * `recording_state` 原有 `distanceM` / `ascentAccumM` / `descentAccumM`，但**没有**
 * `maxAltitudeM` / `minAltitudeM` / `maxSpeedMps` / `pointCount`。
 * 崩溃恢复后这四个值一律从 `null` / `0` 重算 ⇒ 只覆盖「恢复之后」那段，
 * 而 `distanceM` 是**全程值** ⇒ 同一条行程里出现
 * 「最高海拔 < 平均海拔」「最高速度 < 平均速度」这类自相矛盾的数据，
 * 且 `pointCount` 与 `track_point` 实际行数不一致。
 *
 * ## 本迁移做什么
 *
 * 纯 `ADD COLUMN`（**不动任何既有列的类型与可空性**）：
 * - 三个极值列**可空**（null = 「这一场还没测到」⇒ 不冒充 0）；
 * - `pointCount` 用 `DEFAULT -1`（= 「老快照没有这个信息」⇒ 恢复时按未知处理，
 *   与 `trip.steps` 的 `-1 = 不可用` 同一约定）。
 *
 * ⚠ `ALTER TABLE ... ADD COLUMN` 在 minSdk 26 的 SQLite 3.19 上是支持的
 *   （不支持的是 `RENAME COLUMN`）⇒ 无需重建表。
 * ⚠ 默认值必须与 Room 导出的 **13.json** 逐字一致，否则迁移校验失败 ⇒ 升级即崩溃。
 */
val MIGRATION_12_13 = object : Migration(12, 13) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE `recording_state` ADD COLUMN `maxAltitudeM` REAL")
        db.execSQL("ALTER TABLE `recording_state` ADD COLUMN `minAltitudeM` REAL")
        db.execSQL("ALTER TABLE `recording_state` ADD COLUMN `maxSpeedMps` REAL")
        db.execSQL("ALTER TABLE `recording_state` ADD COLUMN `pointCount` INTEGER NOT NULL DEFAULT -1")
    }
}

val MIGRATIONS: Array<Migration> = arrayOf(
    MIGRATION_1_2,
    MIGRATION_2_3,
    MIGRATION_3_4,
    MIGRATION_4_5,
    MIGRATION_5_6,
    MIGRATION_6_7,
    MIGRATION_7_8,
    MIGRATION_8_9,
    MIGRATION_9_10,
    MIGRATION_10_11,
    MIGRATION_11_12,
    MIGRATION_12_13,
)