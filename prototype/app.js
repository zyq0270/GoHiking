/* ============================================================
   去爬山 GoHiking · 交互原型
   依据 docs/PRD.md v1.7 第 6 / 7 / 8 章实现
   页面编号与 PRD 8.1 完全一致：P-01 ~ P-18
   ============================================================ */
(function () {
'use strict';

/* ---------------- 图标 ---------------- */
var P = {
  map:    'M9 3 3 5.2v15.6L9 19l6 2 6-2V5.2L15 7 9 3z|M9 3v16|M15 7v14',
  route:  'M18 9a2 2 0 1 0 0-4 2 2 0 0 0 0 4z|M6 19a2 2 0 1 0 0-4 2 2 0 0 0 0 4z|M8 19h4a4 4 0 0 0 4-4V9',
  hist:   'M3.5 12a8.5 8.5 0 1 0 2.6-6.1|M3 4v4.5h4.5|M12 7.5V12l3 1.8',
  set:    'M4 7h16|M4 12h16|M4 17h16|M9 5.6a1.9 1.9 0 1 0 0 3.8 1.9 1.9 0 1 0 0-3.8|M15 10.6a1.9 1.9 0 1 0 0 3.8 1.9 1.9 0 1 0 0-3.8|M8 15.6a1.9 1.9 0 1 0 0 3.8 1.9 1.9 0 1 0 0-3.8',
  search: 'M11 18a7 7 0 1 0 0-14 7 7 0 0 0 0 14z|M16.2 16.2 21 21',
  layers: 'M12 3 3 7.5l9 4.5 9-4.5L12 3z|M3 12l9 4.5 9-4.5|M3 16.5 12 21l9-4.5',
  plus:   'M12 5v14|M5 12h14',
  locate: 'M12 21s7-6.3 7-11a7 7 0 1 0-14 0c0 4.7 7 11 7 11z|M12 12.6a2.6 2.6 0 1 0 0-5.2 2.6 2.6 0 0 0 0 5.2z',
  back:   'M15 18l-6-6 6-6',
  chevR:  'M9 18l6-6-6-6',
  close:  'M18 6 6 18|M6 6l12 12',
  flag:   'M5 21V4|M5 4h11l-2 4 2 4H5',
  drop:   'M12 3.5s5.5 6 5.5 9.5a5.5 5.5 0 1 1-11 0C6.5 9.5 12 3.5 12 3.5z',
  up:     'M12 19V5|M6 11l6-6 6 6',
  down:   'M12 5v14|M6 13l6 6 6-6',
  cam:    'M3 8.5A2 2 0 0 1 5 6.5h2l1.2-2h7.6L17 6.5h2a2 2 0 0 1 2 2v9a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2v-9z|M12 16.5a3.5 3.5 0 1 0 0-7 3.5 3.5 0 0 0 0 7z',
  play:   'M7 4.5v15l13-7.5-13-7.5z',
  pause:  'M8.5 5v14|M15.5 5v14',
  stop:   'M6.5 6.5h11v11h-11z',
  check:  'M4.5 12.5 9 17l10.5-10.5',
  share:  'M4 12v7a2 2 0 0 0 2 2h12a2 2 0 0 0 2-2v-7|M16 6l-4-4-4 4|M12 2v13',
  exp:    'M12 3v12|M7 11l5 5 5-5|M4 20h16',
  imp:    'M12 17V5|M7 9l5-5 5 5|M4 20h16',
  globe:  'M12 21a9 9 0 1 0 0-18 9 9 0 0 0 0 18z|M3.5 9h17|M3.5 15h17|M12 3c2.5 2.6 3.8 5.5 3.8 9S14.5 18.4 12 21c-2.5-2.6-3.8-5.5-3.8-9S9.5 5.6 12 3z',
  trash:  'M4 7h16|M9 7V4.5h6V7|M6.5 7l1 13h9l1-13|M10 11v6|M14 11v6',
  dots:   'M12 6.6a1.5 1.5 0 1 0 0-3 1.5 1.5 0 0 0 0 3z|M12 13.5a1.5 1.5 0 1 0 0-3 1.5 1.5 0 0 0 0 3z|M12 20.4a1.5 1.5 0 1 0 0-3 1.5 1.5 0 0 0 0 3z',
  edit:   'M4 20h4L19 9l-4-4L4 16v4z|M14 6l4 4',
  warn:   'M12 3 2.5 20h19L12 3z|M12 9.5v5|M12 18h.01',
  folder: 'M3 7a2 2 0 0 1 2-2h4l2 2.5h8a2 2 0 0 1 2 2V18a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2V7z',
  file:   'M14 3H7a2 2 0 0 0-2 2v14a2 2 0 0 0 2 2h10a2 2 0 0 0 2-2V8l-5-5z|M14 3v5h5',
  mtn:    'M3 19h18|M8.5 10 12 5l3.5 5|M6 14l3-4 3 4 2-2.5 2 2.5',
  compass:'M12 3.2a8.8 8.8 0 1 0 0 17.6 8.8 8.8 0 0 0 0-17.6z|M15.9 8.1l-2.2 5.6-5.6 2.2 2.2-5.6z',
  user:   'M12 12a4 4 0 1 0 0-8 4 4 0 0 0 0 8z|M4.5 20a7.5 7.5 0 0 1 15 0',
  refresh:'M20 12a8 8 0 1 1-2.4-5.7|M20 4v5h-5',
  clock:  'M12 21a9 9 0 1 0 0-18 9 9 0 0 0 0 18z|M12 7.5V12l3 2',
  steps:  'M4 20h16|M7 20v-6|M12 20v-9|M17 20v-4',
  info:   'M12 21a9 9 0 1 0 0-18 9 9 0 0 0 0 18z|M12 11v5|M12 8h.01',
  filter: 'M3 5h18|M6 12h12|M10 19h4',
  img:    'M3 5.5A2 2 0 0 1 5 3.5h14a2 2 0 0 1 2 2v13a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2v-13z|M8.5 10a1.8 1.8 0 1 0 0-3.6 1.8 1.8 0 0 0 0 3.6z|M21 16l-5-5-9 9',
  /* 健康设备（可穿戴接入层 §9） */
  wear:   'M9 3.5h6l-.8 3.5H9.8L9 3.5z|M7.5 7h9a1.5 1.5 0 0 1 1.5 1.5v7a1.5 1.5 0 0 1-1.5 1.5h-9A1.5 1.5 0 0 1 6 15.5v-7A1.5 1.5 0 0 1 7.5 7z|M9 20.5h6l-.8-3.5H9.8L9 20.5z',
  bt:     'M7 7l10 10-5 4V3l5 4L7 17',
  btoff:  'M7 7l10 10-5 4V3l5 4L7 17|M3 3l18 18',
  okcirc: 'M12 21a9 9 0 1 0 0-18 9 9 0 0 0 0 18z|M8.4 12.2l2.6 2.6 4.6-5',
  searchoff:'M11 18a7 7 0 1 0 0-14 7 7 0 0 0 0 14z|M16.2 16.2 21 21|M4.5 4.5l13 13',
  unlink: 'M9.5 14.5 14.5 9.5|M13 7.5l2.5-2.5a3.5 3.5 0 0 1 5 5L18 12.5|M11 16.5l-2.5 2.5a3.5 3.5 0 0 1-5-5L6 11.5',
  phone:  'M7.5 3.5h9A1.5 1.5 0 0 1 18 5v14a1.5 1.5 0 0 1-1.5 1.5h-9A1.5 1.5 0 0 1 6 19V5a1.5 1.5 0 0 1 1.5-1.5z|M10.5 17.5h3',
  apps:   'M4 4h6.5v6.5H4z|M13.5 4H20v6.5h-6.5z|M4 13.5h6.5V20H4z|M13.5 13.5H20V20h-6.5z',
  power:  'M12 3v8|M7.4 5.9a7 7 0 1 0 9.2 0',
  block:  'M12 21a9 9 0 1 0 0-18 9 9 0 0 0 0 18z|M5.6 5.6l12.8 12.8',
  help:   'M12 21a9 9 0 1 0 0-18 9 9 0 0 0 0 18z|M9.3 9.4a2.8 2.8 0 1 1 3.3 2.4c-.7.3-1.1 1-1.1 1.8v.4|M12 16.8h.01',
  lock:   'M6.5 10.5h11v9h-11z|M8.8 10.5V7.8a3.2 3.2 0 0 1 6.4 0v2.7|M12 14v2.5',
  battery:'M3.5 8h13A1.5 1.5 0 0 1 18 9.5v5a1.5 1.5 0 0 1-1.5 1.5h-13A1.5 1.5 0 0 1 2 14.5v-5A1.5 1.5 0 0 1 3.5 8z|M20.5 11v2|M5 15v-3.5h3.5V15',
  heart:  'M12 20.5 4.6 13a4.6 4.6 0 0 1 6.5-6.5l.9.9.9-.9A4.6 4.6 0 0 1 19.4 13L12 20.5z',
  watchoff:'M9 3.5h6l-.8 3.5H9.8L9 3.5z|M7.5 7h9a1.5 1.5 0 0 1 1.5 1.5v7a1.5 1.5 0 0 1-1.5 1.5h-9A1.5 1.5 0 0 1 6 15.5v-7A1.5 1.5 0 0 1 7.5 7z|M9 20.5h6l-.8-3.5H9.8L9 20.5z|M3 3l18 18'
};
function ic(n, cls) {
  var d = P[n] || '';
  var paths = d.split('|').map(function (p) { return '<path d="' + p + '"/>'; }).join('');
  return '<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.85" ' +
         'stroke-linecap="round" stroke-linejoin="round"' + (cls ? ' class="' + cls + '"' : '') + '>' + paths + '</svg>';
}

/* ---------------- 国际化 ---------------- */
var STR = {
  zh: {
    app:'去爬山', tab_map:'地图', tab_plan:'计划', tab_hist:'记录', tab_me:'我的',
    cancel:'取消', confirm:'确定', save:'保存', del:'删除', edit:'编辑', rename:'重命名',
    share:'分享', exp:'导出', imp:'导入', back:'返回', done:'完成', close:'关闭',
    search:'搜索', next:'下一步', allow:'允许', allowed:'已允许', deny:'暂不',
    km:'公里', mi:'英里', m:'米', ft:'英尺', step:'步', kcal:'千卡',

    p01_t:'需要以下权限', p01_s:'去爬山是本地优先的应用，所有数据只存在你的手机里。以下权限逐项说明用途，可稍后在设置中修改。',
    p01_loc:'精确位置（GPS）', p01_loc_d:'用于记录完整轨迹、海拔与距离。拒绝则核心功能不可用。',
    p01_notif:'通知', p01_notif_d:'用于记录状态常驻通知栏，锁屏时也能看到进度。',
    p01_sensor:'身体活动（计步）', p01_sensor_d:'用于统计步数。拒绝则降级为加速度计算法估算。',
    p01_all:'全部允许', p01_skip:'稍后设置', p01_need:'需要先授予定位权限',

    p02_hint:'点击地图选点 · 搜索地名 · 点选地图标记',
    p02_blind:'盲步', p02_rec:'开始记录',

    p03_t:'选择起终点', p03_start:'起点', p03_end:'终点', p03_pick:'在地图上点击选择',
    p03_cur:'用我的位置', p03_swap:'交换', p03_next:'下一步：查看推荐',
    p03_need:'请先选择起点和终点', p03_manual:'搜不到？手动规划',
    p03_ph:'搜索山名、登山口、停车场',
    p03_tip_poi:'兴趣点', p03_tip_bus:'公交线路（不支持）', p03_tip_kw:'关键词',

    p04_t:'推荐线路', p04_a:'方案 A · 最优', p04_b:'方案 B · 最短', p04_c:'方案 C · 缓坡',
    p04_est:'预计', p04_asc:'爬升', p04_dist:'距离', p04_diff:'难度', p04_est_tag:'(估算)',
    p04_re:'重新规划', p04_manual:'手动打点', p04_choose:'选择此线路',
    p04_src:'高德步行路径规划 + 自建海拔爬升评估（高德无「登山」模式）',

    p05_t:'手动打途经点', p05_hint:'依次点击地图添加途经点，相邻两点自动连线。适用于野山、无路网区域。',
    p05_n:'已添加', p05_undo:'撤销上一个', p05_straight:'直线连接', p05_snap:'路径吸附',
    p05_finish:'生成线路', p05_need:'至少添加 2 个途经点', p05_limit:'途经点最多 50 个',

    p06_t:'保存计划线路', p06_name:'线路名称', p06_note:'备注（可选）', p06_sum:'全程汇总',

    p07_t:'计划线路', p07_new:'新建计划', p07_empty_t:'还没有计划线路',
    p07_empty_d:'出发前在地图上规划好「怎么上去、怎么下来」，爬山时可以看到蓝线做参照。',
    p07_view:'在地图上查看', p07_assoc:'记录时关联',

    p08_alert:'提醒', p08_on:'开', p08_off:'关', p08_dist:'距离', p08_time:'时长',
    p08_alt:'当前海拔', p08_asc:'累计爬升', p08_steps:'步数',
    p08_mark:'打点', p08_pause:'暂停', p08_resume:'继续', p08_summit:'登顶', p08_stop:'停止',
    p08_gps:'GPS 估算', p08_paused:'已暂停',

    p09_t:'结束记录', p09_q:'要保存这次记录吗？', p09_name:'记录名称', p09_note:'备注（可选）',
    p09_discard:'丢弃', p09_discard_q:'确定丢弃这次记录吗？丢弃后无法恢复。',

    p10_t:'运动记录', p10_tt:'总计', p10_times:'次', p10_empty_t:'还没有运动记录',
    p10_empty_d:'第一次爬山记录从这里开始。点击「开始记录」，轨迹、海拔、步数会自动记下来。',

    p11_ov:'概览', p11_ch:'图表', p11_sp:'分段', p11_mk:'标记', p11_ph:'照片',
    p11_out:'去程', p11_ret:'返程', p11_altchart:'海拔曲线',
    p11_moving:'运动时长', p11_pause:'暂停时长', p11_desc:'累计下降',
    p11_max:'最高海拔', p11_min:'最低海拔', p11_avgspd:'平均速度', p11_pace:'平均配速',
    p11_cal:'卡路里', p11_splits:'分段（每公里）', p11_nomk:'暂无标记',
    p11_src_alt:'海拔来源', p11_src_step:'步数来源',
    p11_health:'健康数据', p11_hr_avg:'心率 · 平均', p11_hr_max:'心率 · 最高',
    p11_hr_min:'心率 · 最低', p11_spo2_avg:'血氧 · 平均', p11_spo2_min:'血氧 · 最低',
    p11_health_src:'数据来源', p11_health_peak:'峰值 %1$d bpm @ %2$d 分钟',
    p11_health_min:'分钟', p11_health_demo:'原型演示 · 健康数据',

    p12_t:'照片地图', p12_sheet:'张照片', p12_nogps:'无位置信息',
    p12_empty_t:'没有带位置信息的照片', p12_empty_d:'授予照片权限后，手机里带 GPS 的照片会按拍摄位置聚合到这里。',

    p13_t:'查看', p13_map:'在地图上查看',

    p14_t:'设置', p14_ver:'版本',
    g_general:'通用', g_alert:'提醒', g_rec:'记录', g_unit:'单位', g_map:'地图', g_data:'数据',
    g_wear:'健康设备', g_privacy:'隐私',
    g_other:'其他', s_reset:'恢复默认设置', s_reset_q:'将所有设置恢复为默认值？',
    s_lang:'语言', s_lang_v:['跟随系统','简体中文','English'],
    s_alert:'提醒总开关', s_voice:'语音播报', s_dalert:'距离提醒', s_dval:'距离阈值',
    s_aalert:'海拔提醒', s_aval:'海拔阈值', s_vibe:'打点震动反馈',
    s_locmode:'定位模式', s_locmode_v:['高精度','省电'], s_autopause:'自动暂停',
    s_screenon:'屏幕常亮', s_bg:'后台记录',
    s_udist:'距离单位', s_udist_v:['公里','英里'], s_ualt:'海拔单位', s_ualt_v:['米','英尺'],
    s_pace:'配速显示', s_pace_v:['配速','速度'],
    s_maptype:'地图类型', s_maptype_v:['标准','卫星'], s_lw:'轨迹线宽', s_lw_v:['细','中','粗'],
    s_photocl:'显示照片聚合',
    s_crs:'导出坐标系', s_crs_v:['GCJ-02','WGS-84'], s_gpx:'附加导出格式', s_gpx_v:['GPX','无'],
    s_media:'备份包含媒体文件', s_cksum:'备份包含校验和', s_conflict:'导入冲突默认策略',
    s_conflict_v:['跳过','覆盖','另存副本','逐条询问'],
    s_expsingle:'导出单条记录 / 批量导出', s_expzip:'导出全量备份（ZIP）', s_impbtn:'导入数据（JSON / ZIP）',
    s_alert_note:'「海拔阈值」是唯一的海拔相关阈值——它同时决定海拔提醒的播报频率和海拔打点的密度。',
    s_nobar:'无气压计设备：该阈值下限自动提到 30 米。',

    p15_t:'关于', p15_repo:'开源地址', p15_lic:'开源协议', p15_priv:'隐私政策', p15_issue:'问题反馈',
    p15_desc:'以地图为核心，面向登山/徒步爱好者的「计划 — 记录 — 回顾」一体化应用。数据只存在本地，可随时完整导出。',

    p21_t:'我的', p21_nick_default:'未设置昵称', p21_nick_hint:'点击可修改昵称 · 仅保存在本机',
    p21_st_trips:'已完成', p21_st_dist:'总里程', p21_st_asc:'总爬升', p21_st_time:'总时长',
    p21_settings:'设置', p21_about:'关于',
    p21_edit:'修改昵称', p21_nick_label:'昵称',

    p16_t:'导出', p16_prep:'正在准备…', p16_done:'导出完成', p16_open:'打开所在文件夹',
    p16_cancel_q:'确定取消导出吗？', p16_file:'文件名',

    p17_t:'导入预览', p17_file:'文件', p17_will:'将导入', p17_conflict:'冲突',
    p17_crs_warn:'该文件的坐标系为 WGS-84，导入时会自动转换为内部使用的 GCJ-02。',
    p17_policy:'冲突处理策略', p17_start:'开始导入', p17_onlyview:'仅预览不导入',
    p17_cnt_t:'运动记录', p17_cnt_r:'计划线路', p17_cnt_m:'媒体文件', p17_range:'时间范围',

    p18_t:'导入结果', p18_ok:'成功', p18_skip:'跳过', p18_fail:'失败', p18_reason:'失败原因',
    p18_pol:'跳过（默认）', p18_pol2:'覆盖', p18_pol3:'另存副本', p18_pol4:'逐条询问',

    p19_walked:'已走', p19_left:'还剩', p19_note:'盲行模式 · 只显示方向和距离',
    p19_end:'结束本次', p19_again:'再走一个',
    p19_voice:'语音播报',

    p20_arrive:'已到达', p20_place:'老鹰崖观景平台', p20_unknown_place:'未知地点',
    p20_lat:'北纬', p20_lng:'东经', p20_thumb:'目标位置缩略图',
    p20_walked:'实际走了', p20_elapsed:'用时', p20_ascent:'爬升', p20_pace:'均配速',
    p20_again:'再走一个', p20_save:'结束并保存', p20_save_plan:'存为计划线路',

    /* 健康设备（可穿戴接入层 §9）——文案取自 docs/WEARABLE-HEALTH-DEVICE.md §9 文案表 */
    w_status_ready:'已连接，数值实时更新',
    w_status_idle:'未连接，指标暂不可用',
    w_status_discovering:'正在搜索设备…',
    w_status_connecting:'正在连接…',
    w_status_syncing_clock:'正在同步设备时间，完成前不显示数值',
    w_status_reconnecting:'重连中，指标暂不可用',
    w_status_unavailable:'不可用：%s',
    w_pill_ready:'已连接', w_pill_idle:'未连接', w_pill_discovering:'正在搜索设备…',
    w_pill_connecting:'正在连接…', w_pill_syncing_clock:'正在同步设备时间',
    w_pill_reconnecting:'重连中', w_pill_unavailable:'不可用',

    w_reason_permission:'没有蓝牙权限', w_reason_permission_fix:'在系统设置里允许「附近设备」',
    w_reason_adapter:'蓝牙已关闭', w_reason_adapter_fix:'打开手机蓝牙后再试',
    w_reason_notpaired:'设备还没有配对', w_reason_notpaired_fix:'先在设备的官方 App 里完成配对',
    w_reason_bound:'设备绑在另一台手机上', w_reason_bound_fix:'先在原来那台手机上解绑',
    w_reason_occupied:'设备正被其他应用占用', w_reason_occupied_fix:'关掉占用它的应用后再试',
    w_reason_notpowered:'设备当前没有在工作', w_reason_notpowered_fix:'这个型号只有插着充电线才会开机，插上再试',
    w_reason_unsupported:'这个固件版本还不支持', w_reason_unsupported_fix:'在设备的官方 App 里升级固件后再试',
    w_reason_nodriver:'这台设备暂不支持', w_reason_nodriver_fix:'换一台，或先在官方 App 里完成配对',
    w_reason_unknown:'暂时用不了', w_reason_unknown_fix:'稍后再试，或换一台设备',

    w_notice_lowbattery:'电量偏低，只剩 %d%%',
    w_notice_notworn:'设备没有佩戴，戴好后会自动恢复',

    w_hr:'心率', w_spo2:'血氧', w_batt:'电量', w_bpm:'bpm', w_pct:'%', w_none:'—',

    w_group:'健康设备', w_page:'健康设备',
    w_entry_desc:'配对手环、戒指或手表，把心率和血氧带进记录',
    w_empty_t:'还没有配对的设备',
    w_empty_d:'配对手环、戒指或手表，把心率和血氧带进记录。',
    w_add:'添加设备',
    w_model:'型号', w_fw:'固件版本', w_conn:'连接状态',
    w_cap_count:'已支持 %d 项',
    w_batt_at:'读取于 %s',
    w_collect_off:'健康数据采集已关闭', w_collect_on:'去开启',

    /* 扫描附近设备（第二条发现来源；PRD F-WEAR-66 / DEV-DESIGN D-142） */
    w_scan_btn:'扫描附近设备',
    w_scan_running:'正在扫描…',
    w_scan_sec:'附近设备',
    w_scan_count:'附近 %d 台',
    w_scan_sig_strong:'信号强', w_scan_sig_medium:'信号中', w_scan_sig_weak:'信号弱',
    w_scan_perm_t:'需要「附近设备」权限才能扫描',
    w_scan_perm_d:'Android 要求「附近设备」权限才能发现蓝牙设备；拒绝后仍可使用已配对的设备。',
    w_scan_fail:'扫描失败：%s',
    w_scan_empty:'附近没扫到设备。确认戒指已唤醒并靠近手机。',
    w_scan_demo:'原型演示',

    w_pair_t:'添加设备',
    w_pair_perm_t:'需要蓝牙权限',
    w_pair_perm_d:'搜索手环、戒指和手表需要「附近设备」权限。',
    w_pair_perm_loc:'在 Android 11 及更早的系统上，定位权限要改成「精确位置」，否则扫不到任何设备。',
    w_pair_allow:'允许扫描', w_pair_settings:'去系统设置',
    w_pair_scan_t:'正在搜索附近的设备…',
    w_pair_scan_d:'请戴上设备，并让它靠近手机。',
    w_pair_found:'找到 %d 台设备', w_pair_signal:'信号 %d',
    w_pair_stop:'停止搜索', w_pair_btn:'配对',
    w_pair_pairing:'正在配对…',
    w_pair_pairing_d:'如果设备有提示，请在它上面确认配对。',
    w_pair_fail_t:'配对失败',
    w_pair_fail_d:'设备可能已经被另一台手机占用，或需要你先在它的官方 App 里完成配对。',
    w_pair_empty_t:'没找到设备',
    w_pair_empty_d:'确认设备已开机、没有被其他应用占用，然后重新搜索。',
    w_pair_ok:'配对成功', w_pair_again:'重新搜索',

    w_detail_t:'设备详情', w_info_sec:'设备信息',
    w_ident:'设备标识',
    w_ident_d:'MAC、序列号等标识只留在本机，不导出也不上传。',
    w_cap_sec:'可用指标',
    w_cap_none_t:'这台设备没有可用的健康指标',
    w_cap_none_d:'它能连上，但没有能读懂的健康数据。',
    w_cap_unlisted:'没有列出的指标，这台设备不支持。',
    w_delivery_stream:'实时', w_delivery_snapshot:'按需读取',
    w_unbind:'解绑设备', w_unbind_t:'解绑这台设备？',
    w_unbind_d:'解绑后 GoHiking 不再连接这台设备，也不会再读到它的数据。',
    w_unbind_done:'已解绑',

    w_priv_collect:'采集健康数据',
    w_priv_collect_d:'关闭后不再连接手环、戒指或手表，也不会采集心率和血氧。',
    w_priv_collect_off:'当前已关闭，不会连接任何设备。',
    w_priv_save:'保存到运动记录',
    w_priv_save_d:'记录时把心率、血氧等设备数据写进这次运动记录，之后能在记录详情里查看，并随记录一起导出。关掉后只在 App 打开时显示，不保存。',
    w_priv_save_off:'已关闭：设备数据不会写进运动记录，也不会随记录导出。',
    w_priv_save_need:'需要先开启「采集健康数据」',
    w_priv_ident:'设备标识',
    w_priv_ident_d:'MAC、序列号等标识只留在本机，不导出也不上传。',

    w_demo:'原型演示 · 设备卡状态'
  },
  en: {
    app:'GoHiking', tab_map:'Map', tab_plan:'Plan', tab_hist:'History', tab_me:'Me',
    cancel:'Cancel', confirm:'OK', save:'Save', del:'Delete', edit:'Edit', rename:'Rename',
    share:'Share', exp:'Export', imp:'Import', back:'Back', done:'Done', close:'Close',
    search:'Search', next:'Next', allow:'Allow', allowed:'Allowed', deny:'Not now',
    km:'km', mi:'mi', m:'m', ft:'ft', step:'steps', kcal:'kcal',

    p01_t:'Permissions needed', p01_s:'GoHiking is local-first — all data stays on your device. Each permission is explained below and can be changed later in Settings.',
    p01_loc:'Precise location (GPS)', p01_loc_d:'For recording the full track, altitude and distance. Denying this disables core features.',
    p01_notif:'Notifications', p01_notif_d:'For the persistent recording notification you can see while the screen is off.',
    p01_sensor:'Activity recognition (steps)', p01_sensor_d:'For step counting. If denied, falls back to an accelerometer algorithm.',
    p01_all:'Allow all', p01_skip:'Set later', p01_need:'Location permission is required',

    p02_hint:'Tap the map · Search a place · Tap a map label',
    p02_blind:'Blind walk', p02_rec:'Start recording',

    p03_t:'Pick start / end', p03_start:'Start', p03_end:'End', p03_pick:'Tap the map to choose',
    p03_cur:'Use my location', p03_swap:'Swap', p03_next:'Next: view suggestions',
    p03_need:'Please pick both start and end', p03_manual:'No results? Plan manually',
    p03_ph:'Search mountain, trailhead, parking',
    p03_tip_poi:'Place', p03_tip_bus:'Bus line (unsupported)', p03_tip_kw:'Keyword',

    p04_t:'Suggested routes', p04_a:'Option A · Best', p04_b:'Option B · Shortest', p04_c:'Option C · Gentle',
    p04_est:'Est.', p04_asc:'Ascent', p04_dist:'Distance', p04_diff:'Difficulty', p04_est_tag:'(est.)',
    p04_re:'Re-plan', p04_manual:'Add points manually', p04_choose:'Use this route',
    p04_src:'AMap walking routing + our own ascent model (AMap has no hiking mode)',

    p05_t:'Add waypoints manually', p05_hint:'Tap the map to add waypoints in order; consecutive points are connected automatically. For untracked mountains and areas without road data.',
    p05_n:'Added', p05_undo:'Undo last', p05_straight:'Straight line', p05_snap:'Snap to paths',
    p05_finish:'Build route', p05_need:'Add at least 2 waypoints', p05_limit:'Maximum 50 waypoints',

    p06_t:'Save planned route', p06_name:'Route name', p06_note:'Note (optional)', p06_sum:'Full trip',

    p07_t:'Planned routes', p07_new:'New plan', p07_empty_t:'No planned routes yet',
    p07_empty_d:'Plan how to go up and how to come down before you leave; the blue line shows as a reference while hiking.',
    p07_view:'Show on map', p07_assoc:'Link while recording',

    p08_alert:'Alerts', p08_on:'On', p08_off:'Off', p08_dist:'Distance', p08_time:'Duration',
    p08_alt:'Altitude', p08_asc:'Ascent', p08_steps:'Steps',
    p08_mark:'Mark', p08_pause:'Pause', p08_resume:'Resume', p08_summit:'Summit', p08_stop:'Stop',
    p08_gps:'GPS est.', p08_paused:'Paused',

    p09_t:'Finish recording', p09_q:'Save this trip?', p09_name:'Trip name', p09_note:'Note (optional)',
    p09_discard:'Discard', p09_discard_q:'Discard this trip? This cannot be undone.',

    p10_t:'Trips', p10_tt:'Total', p10_times:'trips', p10_empty_t:'No trips yet',
    p10_empty_d:'Your first hike starts here. Tap Start recording and the track, altitude and steps are logged automatically.',

    p11_ov:'Overview', p11_ch:'Charts', p11_sp:'Splits', p11_mk:'Markers', p11_ph:'Photos',
    p11_out:'Outbound', p11_ret:'Return', p11_altchart:'Altitude profile',
    p11_moving:'Moving time', p11_pause:'Paused time', p11_desc:'Total descent',
    p11_max:'Max altitude', p11_min:'Min altitude', p11_avgspd:'Avg speed', p11_pace:'Avg pace',
    p11_cal:'Calories', p11_splits:'Splits (per km)', p11_nomk:'No markers',
    p11_src_alt:'Altitude source', p11_src_step:'Step source',
    p11_health:'Health data', p11_hr_avg:'Heart rate · avg', p11_hr_max:'Heart rate · max',
    p11_hr_min:'Heart rate · min', p11_spo2_avg:'Blood oxygen · avg', p11_spo2_min:'Blood oxygen · min',
    p11_health_src:'Data source', p11_health_peak:'Peak %1$d bpm at %2$d min',
    p11_health_min:'min', p11_health_demo:'Prototype demo · health data',

    p12_t:'Photo map', p12_sheet:'photos', p12_nogps:'No location',
    p12_empty_t:'No geotagged photos', p12_empty_d:'After granting photo access, photos with GPS will be clustered here by where they were taken.',

    p13_t:'View', p13_map:'Show on map',

    p14_t:'Settings', p14_ver:'Version',
    g_general:'General', g_alert:'Alerts', g_rec:'Recording', g_unit:'Units', g_map:'Map', g_data:'Data',
    g_wear:'Health devices', g_privacy:'Privacy',
    g_other:'Other', s_reset:'Restore default settings', s_reset_q:'Restore all settings to their default values?',
    s_lang:'Language', s_lang_v:['Follow system','简体中文','English'],
    s_alert:'Master alert switch', s_voice:'Voice announcement', s_dalert:'Distance alert', s_dval:'Distance interval',
    s_aalert:'Altitude alert', s_aval:'Altitude interval', s_vibe:'Haptic feedback',
    s_locmode:'Location mode', s_locmode_v:['High accuracy','Battery saver'], s_autopause:'Auto pause',
    s_screenon:'Keep screen on', s_bg:'Background recording',
    s_udist:'Distance unit', s_udist_v:['km','mi'], s_ualt:'Altitude unit', s_ualt_v:['m','ft'],
    s_pace:'Pace display', s_pace_v:['Pace','Speed'],
    s_maptype:'Map type', s_maptype_v:['Standard','Satellite'], s_lw:'Track width', s_lw_v:['Thin','Medium','Thick'],
    s_photocl:'Show photo clusters',
    s_crs:'Export CRS', s_crs_v:['GCJ-02','WGS-84'], s_gpx:'Extra export format', s_gpx_v:['GPX','None'],
    s_media:'Include media in backup', s_cksum:'Include checksums', s_conflict:'Default import conflict policy',
    s_conflict_v:['Skip','Overwrite','Save as copy','Ask each time'],
    s_expsingle:'Export one trip / batch export', s_expzip:'Export full backup (ZIP)', s_impbtn:'Import data (JSON / ZIP)',
    s_alert_note:'Altitude interval is the only altitude threshold — it controls both how often alerts fire and how dense altitude markers are.',
    s_nobar:'On devices without a barometer the lower bound is raised to 30 m automatically.',

    p15_t:'About', p15_repo:'Repository', p15_lic:'License', p15_priv:'Privacy policy', p15_issue:'Report an issue',
    p15_desc:'A map-centric, all-in-one plan / record / review app for hikers. Data stays local and can be exported in full at any time.',

    p21_t:'Me', p21_nick_default:'No nickname', p21_nick_hint:'Tap to rename — stored on this device only',
    p21_st_trips:'Finished', p21_st_dist:'Total distance', p21_st_asc:'Total ascent', p21_st_time:'Total time',
    p21_settings:'Settings', p21_about:'About',
    p21_edit:'Edit nickname', p21_nick_label:'Nickname',

    p16_t:'Export', p16_prep:'Preparing…', p16_done:'Export complete', p16_open:'Open folder',
    p16_cancel_q:'Cancel the export?', p16_file:'File name',

    p17_t:'Import preview', p17_file:'File', p17_will:'To import', p17_conflict:'Conflicts',
    p17_crs_warn:'This file uses WGS-84. It will be converted to the internal CRS (GCJ-02) on import.',
    p17_policy:'Conflict policy', p17_start:'Start import', p17_onlyview:'Preview only',
    p17_cnt_t:'Trips', p17_cnt_r:'Planned routes', p17_cnt_m:'Media files', p17_range:'Time range',

    p18_t:'Import result', p18_ok:'Imported', p18_skip:'Skipped', p18_fail:'Failed', p18_reason:'Failures',
    p18_pol:'Skip (default)', p18_pol2:'Overwrite', p18_pol3:'Save as copy', p18_pol4:'Ask each time',

    p19_walked:'Walked', p19_left:'Remaining', p19_note:'Blind walk · direction and distance only',
    p19_end:'End this walk', p19_again:'Another one',
    p19_voice:'Voice guidance',

    p20_arrive:'Arrived', p20_place:'Eagle Cliff Overlook', p20_unknown_place:'Unknown place',
    p20_lat:'Lat', p20_lng:'Lng', p20_thumb:'Target location',
    p20_walked:'Walked', p20_elapsed:'Time', p20_ascent:'Ascent', p20_pace:'Avg pace',
    p20_again:'Another one', p20_save:'Finish & save', p20_save_plan:'Save as planned route',

    /* 健康设备（可穿戴接入层 §9） */
    w_status_ready:'Connected, values are live',
    w_status_idle:'Not connected, metrics unavailable',
    w_status_discovering:'Searching for devices…',
    w_status_connecting:'Connecting…',
    w_status_syncing_clock:'Syncing device time, values appear once it is synced',
    w_status_reconnecting:'Reconnecting, metrics unavailable',
    w_status_unavailable:'Unavailable: %s',
    w_pill_ready:'Connected', w_pill_idle:'Not connected', w_pill_discovering:'Searching…',
    w_pill_connecting:'Connecting…', w_pill_syncing_clock:'Syncing device time',
    w_pill_reconnecting:'Reconnecting…', w_pill_unavailable:'Unavailable',

    w_reason_permission:'Bluetooth permission is missing', w_reason_permission_fix:'Allow "Nearby devices" in system settings',
    w_reason_adapter:'Bluetooth is turned off', w_reason_adapter_fix:'Turn Bluetooth on and try again',
    w_reason_notpaired:'Device is not paired', w_reason_notpaired_fix:'Pair it in the vendor app first',
    w_reason_bound:'Device is bound to another phone', w_reason_bound_fix:'Unbind it on the phone it is paired with',
    w_reason_occupied:'Another app is using the device', w_reason_occupied_fix:'Close that app and try again',
    w_reason_notpowered:'The device is not powered on', w_reason_notpowered_fix:'This model only turns on while charging — plug it in',
    w_reason_unsupported:'This firmware version is not supported yet', w_reason_unsupported_fix:'Update the firmware in the vendor app and try again',
    w_reason_nodriver:'This device isn\'t supported yet', w_reason_nodriver_fix:'Try another device, or pair it in the vendor app first',
    w_reason_unknown:'Temporarily unavailable', w_reason_unknown_fix:'Try again later, or use another device',

    w_notice_lowbattery:'Low battery, only %d%% left',
    w_notice_notworn:'Device not being worn, it resumes once you put it on',

    w_hr:'Heart rate', w_spo2:'Blood oxygen', w_batt:'Battery', w_bpm:'bpm', w_pct:'%', w_none:'—',

    w_group:'Health devices', w_page:'Health devices',
    w_entry_desc:'Pair a band, ring or watch to bring heart rate and blood oxygen into your hikes',
    w_empty_t:'No device paired yet',
    w_empty_d:'Pair a band, ring or watch to bring heart rate and blood oxygen into your hikes.',
    w_add:'Add device',
    w_model:'Model', w_fw:'Firmware', w_conn:'Connection',
    w_cap_count:'%d supported',
    w_batt_at:'Read at %s',
    w_collect_off:'Health data collection is off', w_collect_on:'Turn on',

    /* Scan for nearby devices (second discovery source; PRD F-WEAR-66 / DEV-DESIGN D-142) */
    w_scan_btn:'Scan for nearby devices',
    w_scan_running:'Scanning…',
    w_scan_sec:'Nearby devices',
    w_scan_count:'%d nearby',
    w_scan_sig_strong:'Strong signal', w_scan_sig_medium:'Medium signal', w_scan_sig_weak:'Weak signal',
    w_scan_perm_t:'Nearby-devices permission required to scan',
    w_scan_perm_d:'Android needs the nearby-devices permission to discover Bluetooth devices. Paired devices still work without it.',
    w_scan_fail:'Scan failed: %s',
    w_scan_empty:'No devices found. Wake the ring and keep it close to the phone.',
    w_scan_demo:'Demo',

    w_pair_t:'Add device',
    w_pair_perm_t:'Bluetooth permission needed',
    w_pair_perm_d:'Searching for a band, ring or watch needs the "Nearby devices" permission.',
    w_pair_perm_loc:'On Android 11 and earlier, location must be set to "Precise", or no device can be found.',
    w_pair_allow:'Allow scanning', w_pair_settings:'Open settings',
    w_pair_scan_t:'Searching for nearby devices…',
    w_pair_scan_d:'Put the device on and keep it close to your phone.',
    w_pair_found:'Found %d device(s)', w_pair_signal:'Signal %d',
    w_pair_stop:'Stop search', w_pair_btn:'Pair',
    w_pair_pairing:'Pairing…',
    w_pair_pairing_d:'If the device asks, confirm the pairing on it.',
    w_pair_fail_t:'Pairing failed',
    w_pair_fail_d:'The device may be taken by another phone, or it may need to be paired in its own app first.',
    w_pair_empty_t:'No device found',
    w_pair_empty_d:'Make sure the device is on and not used by another app, then search again.',
    w_pair_ok:'Paired', w_pair_again:'Search again',

    w_detail_t:'Device details', w_info_sec:'Device information',
    w_ident:'Device identifiers',
    w_ident_d:'MAC address, serial number and similar identifiers stay on this phone. They are never exported or uploaded.',
    w_cap_sec:'Available metrics',
    w_cap_none_t:'This device has no health metrics',
    w_cap_none_d:'It connects, but there is no health data we can read.',
    w_cap_unlisted:'Metrics that are not listed are not supported by this device.',
    w_delivery_stream:'Live', w_delivery_snapshot:'Read on demand',
    w_unbind:'Unbind device', w_unbind_t:'Unbind this device?',
    w_unbind_d:'GoHiking will stop connecting to this device and stop reading its data.',
    w_unbind_done:'Device unbound',

    w_priv_collect:'Collect health data',
    w_priv_collect_d:'When this is off, GoHiking stops connecting to your band, ring or watch and collects no heart rate or blood oxygen.',
    w_priv_collect_off:'Currently off. No device is connected.',
    w_priv_save:'Save to trip records',
    w_priv_save_d:'While recording, heart rate, blood oxygen and other device data are written into this trip. You can view them in the trip details later, and they travel with the record when you export it. When off, the data is only shown while the app is open and is never saved.',
    w_priv_save_off:'Off: device data is not written into trip records and is not included when you export.',
    w_priv_save_need:'Turn on "Collect health data" first',
    w_priv_ident:'Device identifiers',
    w_priv_ident_d:'MAC address, serial number and similar identifiers stay on this phone. They are never exported or uploaded.',

    w_demo:'Prototype demo · device card state'
  }
};

/* 难度枚举（PRD v1.6：存枚举不存译文） */
var DIFF = { EASY:{zh:'轻松',en:'Easy'}, MODERATE:{zh:'中等',en:'Moderate'}, HARD:{zh:'困难',en:'Hard'},
             CHALLENGING:{zh:'挑战',en:'Challenging'} };

/* ---------------- 状态 ---------------- */
var S = {
  lang: 'zh',
  page: 'p01',
  perms: { loc:false, notif:false, sensor:false, media:false },
  plan: { start:null, end:null, picking:'start', q:'', mode:'auto', sel:0, wps:[], snap:'straight',
          name:'', note:'' },
  routes: [
    { id:'pr-001', name:'梧桐山 泰山涧→好汉坡', nameEn:'Wutongshan, Taishanjian → HaoHanPo',
      dist:8456, asc:650, desc:630, min:146, diff:'MODERATE', created:'2026-09-18', legs:true }
  ],
  trips: [],
  profile: { nick:'' },
  rec: { active:false, paused:false, sec:0, dist:0, asc:0, desc:0, steps:0, alt:120,
         markers:[], name:'梧桐山', note:'', lastD:0, lastA:0, lastDE:0 },
  cur: null,               // 当前查看的记录
  tab11: 'ov',
  healthDemo: 'full',      // 记录详情页 · 健康数据区块的演示态：full | hr | none
  selPhoto: 0,
  sheetCluster: null,
  exp: { running:false, pct:0, done:false },
  imp: { policy:'skip' },
  mapLayer: 'route',
  picking: false,
  /* 健康设备（可穿戴接入层 §9）：rec 是「记录页设备指标卡」的演示状态，
     同时驱动设备 d1，保证三屏同一状态同一句同一图标。 */
  wear: {
    rec: { state:'READY', reason:null, advisory:null, hidden:null },
    devices: [
      { id:'d1', name:'智能手环 A5', model:'Smart Band A5', fw:'1.8', batt:68, battAt:'14:32',
        caps:['HEART_RATE','SPO2','BATTERY'], fixed:null },
      { id:'d2', name:'运动手环', model:'Band 3', fw:'2.1', batt:null, battAt:null,
        caps:['HEART_RATE','BATTERY'],
        fixed:{ state:'UNAVAILABLE', reason:'NOT_BOUND_TO_THIS_PHONE' } },
      { id:'d3', name:'智能戒指', model:'Smart Ring 01', fw:'—', batt:null, battAt:null,
        caps:[], fixed:{ state:'IDLE', reason:null } }
    ],
    pair: { phase:'perm', name:'智能手环 A5' },
    cur: 'd1',
    /* 「扫描附近设备」（第二条发现来源；PRD F-WEAR-66 / DEV-DESIGN D-142）。
       phase: idle / scanning / found / empty / failed / denied
       ⚠ 结果里**只有固定型号名 + 信号档位**—— 绝不显示广播名 / MAC 尾号。 */
    scan: { phase:'idle', results:[
      { model:'LuckRing', sig:'strong' },
      { model:'LuckRing', sig:'medium' }
    ] }
  }
};

/* 演示用样本记录 */
var SAMPLE = {
  id:'t1', name:'梧桐山', nameEn:'Wutongshan', date:'2026-09-19 07:12',
  dur:11820, moving:9980, paused:1840, dist:8234, asc:620, desc:616,
  max:944, min:120, steps:15230, kcal:850, altSrc:'BAROMETER_FUSED', stepSrc:'SENSOR_COUNTER',
  out:{d:4310,a:620,de:41,t:6377}, ret:{d:3924,a:39,de:575,t:5443},
  markers:[
    {t:'SUMMIT',  n:1, ts:'09:58', alt:944, extra:'', note:'大梧桐顶'},
    {t:'ALERT_ASCENT', n:3, ts:'08:47', alt:420, extra:'+300m', note:''},
    {t:'ALERT_DISTANCE', n:5, ts:'08:32', alt:311, extra:'5000m', note:''},
    {t:'MANUAL',  n:1, ts:'08:12', alt:186, extra:'', note:'补水点'}
  ]
};
S.trips = [SAMPLE];

/* 地图几何（百分比坐标） */
var TRACK = [[6,90],[13,85],[20,81],[27,76],[34,72],[41,67],[47,62],[53,57],[59,51],[65,46],[71,42],[78,45],[85,52],[91,60]];
var POIS = [
  {n:'梧桐山村', nEn:'Wutongshan Village', x:6,  y:90, k:'poi', a:'广东省深圳市罗湖区'},
  {n:'泰山涧',   nEn:'Taishan Stream',     x:34, y:72, k:'poi', a:'登山口 · Trailhead'},
  {n:'大梧桐顶', nEn:'Wutong Summit',      x:71, y:42, k:'poi', a:'海拔 943.7m · 943.7 m'},
  {n:'好汉坡',   nEn:'Haohan Slope',       x:59, y:51, k:'poi', a:'陡坡 · Steep section'},
  {n:'停车场',   nEn:'Parking',            x:13, y:85, k:'poi', a:'梧桐山村停车场'}
];
var CLUSTERS = [
  {x:20,y:81,n:7}, {x:41,y:67,n:3}, {x:59,y:51,n:12}, {x:71,y:42,n:18}, {x:85,y:52,n:5}
];

/* ---------------- 工具 ---------------- */
/* 昵称长度上限（F-PROF-01，与 App 的 MAX_NICKNAME_LENGTH 保持一致） */
var NICK_MAX = 24;
function L() { return S.lang; }
function t(k) { var d = STR[L()]; return (d && d[k] != null) ? d[k] : (STR.zh[k] != null ? STR.zh[k] : k); }
function esc(s) { return String(s == null ? '' : s).replace(/[&<>"]/g, function (c) {
  return { '&':'&amp;','<':'&lt;','>':'&gt;','"':'&quot;' }[c]; }); }
function nm(o) { return L() === 'en' && o.nameEn ? o.nameEn : o.name; }
function dif(d) { return DIFF[d] ? DIFF[d][L()] : d; }
/* 带参数的文案：%s / %d 按出现顺序替换（文案本身仍是 strings.xml 的唯一来源） */
function tf(k) {
  var s = t(k), args = Array.prototype.slice.call(arguments, 1), i = 0;
  return s.replace(/%%|%s|%d/g, function (m) {
    if (m === '%%') return '@@PCT@@';   /* %% 先占位，避免被后面的替换吃掉 */
    return i < args.length ? String(args[i++]) : m;
  }).split('@@PCT@@').join('%');
}

function fmtDur(sec) {
  sec = Math.max(0, Math.round(sec));
  var h = Math.floor(sec / 3600), m = Math.floor(sec % 3600 / 60), s = sec % 60;
  var pad = function (v) { return v < 10 ? '0' + v : '' + v; };
  return h > 0 ? h + ':' + pad(m) + ':' + pad(s) : pad(m) + ':' + pad(s);
}
function fmtDurShort(sec) {
  var h = Math.floor(sec / 3600), m = Math.round(sec % 3600 / 60);
  if (L() === 'en') return h > 0 ? h + 'h' + m + 'm' : m + 'm';
  return h > 0 ? h + '小时' + m + '分' : m + '分钟';
}
function fmtDist(m) {
  if (S.settings.udist === 'mi') { var mi = m / 1609.344; return mi.toFixed(2) + ' ' + t('mi'); }
  return (m / 1000).toFixed(2) + ' ' + t('km');
}
function fmtAlt(m) {
  if (S.settings.ualt === 'ft') return Math.round(m * 3.28084) + ' ' + t('ft');
  return Math.round(m) + ' ' + t('m');
}
function fmtAltN(m) {
  if (S.settings.ualt === 'ft') return Math.round(m * 3.28084);
  return Math.round(m);
}
function altUnit() { return S.settings.ualt === 'ft' ? t('ft') : t('m'); }

/* 默认设置（PRD 6.7） */
S.settings = {
  lang:'zh', alert:true, voice:true, dalert:true, dval:100, aalert:true, aval:100, vibe:true,
  locmode:'high', autopause:false, screenon:true, bg:true,
  udist:'km', ualt:'m', pace:'pace',
  maptype:'std', lw:'mid', photocl:true,
  crs:'GCJ-02', gpx:'none', media:false, cksum:true, conflict:'skip',
  wearcollect:true,   /* 健康数据采集（§9.6） */
  wearSave:true       /* 保存到运动记录（把设备数据写进行程记录） */
};

/* ---------------- 地图绘制 ---------------- */
function contours() {
  var out = '';
  for (var i = 0; i < 13; i++) {
    var y0 = -6 + i * 30, d = 'M -8 ' + y0;
    for (var x = 0; x <= 108; x += 6) {
      var y = y0 + Math.sin((x + i * 26) / 22) * 13 + Math.sin((x + i * 11) / 10) * 5;
      d += ' L ' + x + ' ' + y.toFixed(1);
    }
    out += '<path d="' + d + '" fill="none" stroke="' + (i % 4 === 0 ? '#C9D9BB' : '#D8E4CC') +
           '" stroke-width="' + (i % 4 === 0 ? 1.4 : 0.9) + '"/>';
  }
  return '<svg class="contours" viewBox="0 0 100 340" preserveAspectRatio="none">' + out + '</svg>';
}
function poly(pts, color, w, dash) {
  if (!pts.length) return '';
  var d = pts.map(function (p, i) { return (i ? 'L' : 'M') + p[0] + ' ' + p[1]; }).join(' ');
  return '<path d="' + d + '" fill="none" stroke="' + color + '" stroke-width="' + w + '" ' +
         'stroke-linecap="round" stroke-linejoin="round" vector-effect="non-scaling-stroke"' +
         (dash ? ' stroke-dasharray="' + dash + '"' : '') + ' opacity=".92"/>';
}
function markerHTML(m) {
  var cls = '', inner = '';
  if (m.t === 'SUMMIT') { cls = 'summit'; inner = '<i class="flag"></i>'; }
  else if (m.t === 'ALERT_ASCENT') { cls = 'asc'; inner = '<i class="dot"></i>'; }
  else if (m.t === 'ALERT_DESCENT') { cls = 'desc'; inner = '<i class="dot"></i>'; }
  else if (m.t === 'ALERT_DISTANCE') { cls = 'dist'; inner = '<i class="dot"></i>'; }
  else if (m.t === 'MANUAL') { cls = 'manual'; inner = '<i class="drop"></i>'; }
  else if (m.t === 'WP') { cls = 'wp'; inner = '<i class="wp">' + m.n + '</i>'; }
  else if (m.t === 'START' || m.t === 'END') {
    cls = 'endpoint'; inner = '<i class="dot" style="background:' +
          (m.t === 'START' ? '#2F80ED' : '#1B4F9C') + ';width:14px;height:14px"></i>';
  }
  return '<div class="mk ' + cls + '" style="left:' + m.x + '%;top:' + m.y + '%">' + inner +
         (m.label ? '<span class="lbl">' + esc(m.label) + '</span>' : '') + '</div>';
}
function bluedot() { return '<div class="mk bluedot" style="left:6%;top:90%"><i></i></div>'; }

/* ---------------- 通用片段 ---------------- */
function appbar(title, rightHTML, backTo) {
  return '<div class="appbar">' +
    (backTo ? '<button class="iconbtn" data-go="' + backTo + '">' + ic('back') + '</button>'
            : '<span style="width:4px"></span>') +
    '<span>' + esc(title) + '</span><span class="sp"></span>' + (rightHTML || '') + '</div>';
}
function tabbar() {
  var items = [['p02','map',t('tab_map')], ['p07','route',t('tab_plan')],
               ['p10','hist',t('tab_hist')], ['p21','user',t('tab_me')]];
  return '<div class="tabbar">' + items.map(function (it) {
    return '<div class="tab' + (S.page === it[0] ? ' on' : '') + '" data-go="' + it[0] + '">' +
           ic(it[1]) + '<span>' + it[2] + '</span></div>';
  }).join('') + '</div>';
}
function miniTrack() {
  return '<svg viewBox="0 0 100 40" preserveAspectRatio="none">' +
    '<path d="' + TRACK.map(function (p, i) { return (i ? 'L' : 'M') + p[0] + ' ' + (p[1] - 40); }).join(' ') +
    '" fill="none" stroke="#E24B4A" stroke-width="3" stroke-linecap="round" vector-effect="non-scaling-stroke"/></svg>';
}
/* 底部操作区：两列等宽网格平铺；数量为奇数时，最后一个独占整行。
   统一入口，避免各页面手写时宽度不一致或挤在一起。
   list: [{label, icon, act|go, cls}] */
function acts(list) {
  var odd = list.length % 2 === 1;
  var h = '<div class="acts">';
  list.forEach(function (b, i) {
    var wide = (odd && i === list.length - 1);   // 奇数个时末位独占整行（n=1 即整行）
    h += '<button class="btn ' + (b.cls || 'gray') + (wide ? ' wide' : '') + '"' +
      (b.go ? ' data-go="' + b.go + '"' : '') +
      (b.act ? ' data-act="' + b.act + '"' : '') +
      (b.data ? ' ' + b.data : '') + '>' +
      (b.icon ? ic(b.icon) : '') + '<span>' + esc(b.label) + '</span></button>';
  });
  return h + '</div>';
}
function toast(msg) {
  var el = document.getElementById('toast');
  el.textContent = msg; el.classList.add('show');
  clearTimeout(el._t); el._t = setTimeout(function () { el.classList.remove('show'); }, 2400);
}
function dialog(title, msg, btns) {
  var b = btns.map(function (x) {
    return '<button class="' + (x.cls || '') + '" data-act="' + x.act + '">' + esc(x.label) + '</button>';
  }).join('');
  return '<div class="dlg"><div class="box"><div class="t">' + esc(title) + '</div>' +
    (msg ? '<div class="m">' + msg + '</div>' : '') + '<div class="b">' + b + '</div></div></div>';
}

/* ============================================================
   健康设备（可穿戴接入层 §9）
   —— 状态词汇表是**唯一口径**：记录页 / 设备列表 / 设备详情 三屏共用
      下面的 wearStatusText() / wearStatusIcon()，措辞与图标不许各屏自造。
   ============================================================ */

/* 不可用原因 → 短句 + 行动句 + 图标（§9.0.3） */
var WEAR_REASONS = [
  ['PERMISSION_MISSING',      'w_reason_permission',  'w_reason_permission_fix',  'lock'],
  ['ADAPTER_OFF',             'w_reason_adapter',     'w_reason_adapter_fix',     'btoff'],
  ['NOT_PAIRED',              'w_reason_notpaired',   'w_reason_notpaired_fix',   'unlink'],
  ['NOT_BOUND_TO_THIS_PHONE', 'w_reason_bound',       'w_reason_bound_fix',       'phone'],
  ['HOST_OCCUPIED',           'w_reason_occupied',    'w_reason_occupied_fix',    'apps'],
  ['DEVICE_NOT_POWERED',      'w_reason_notpowered',  'w_reason_notpowered_fix',  'power'],
  ['UNSUPPORTED',             'w_reason_unsupported', 'w_reason_unsupported_fix', 'block'],
  ['NO_SUPPORTED_DRIVER',     'w_reason_nodriver',    'w_reason_nodriver_fix',    'block'],
  ['UNKNOWN',                 'w_reason_unknown',     'w_reason_unknown_fix',     'help']
];
function wearReason(reason) {
  var r = WEAR_REASONS.filter(function (x) { return x[0] === reason; })[0] || WEAR_REASONS[7];
  return { text: t(r[1]), fix: t(r[2]), icon: r[3] };
}
/* 状态整句（三屏共用；不可用时把原因短句嵌进去） */
function wearStatusText(state, reason) {
  if (state === 'UNAVAILABLE') return tf('w_status_unavailable', wearReason(reason).text);
  return t('w_status_' + String(state).toLowerCase());
}
/* 状态图标（三屏共用） */
function wearStatusIcon(state) {
  if (state === 'UNAVAILABLE') return 'warn';
  return { READY:'okcirc', IDLE:'btoff', DISCOVERING:'search', CONNECTING:'bt',
           SYNCING_CLOCK:'clock', RECONNECTING:'refresh' }[state] || 'warn';
}
/* 状态胶囊用的短词 */
function wearPillText(state) { return t('w_pill_' + String(state).toLowerCase()); }
function wearPillCls(state) {
  return state === 'READY' ? 'b' : (state === 'UNAVAILABLE' ? 'r' : 'n');
}
/* 健康能力 → 名称 / 图标 / 单位 / 取值形态（§3.1 只有 4 个健康能力） */
var WEAR_CAPS = {
  HEART_RATE:  { icon:'heart',   unit:'w_bpm', delivery:'w_delivery_stream' },
  SPO2:        { icon:'drop',    unit:'w_pct', delivery:'w_delivery_stream' },
  BATTERY:     { icon:'battery', unit:'w_pct', delivery:'w_delivery_snapshot' },
  DEVICE_INFO: { icon:'info',    unit:null,    delivery:'w_delivery_snapshot' }
};
function wearCapMeta(cap) { return WEAR_CAPS[cap] || { icon:'info', unit:null, delivery:'w_delivery_snapshot' }; }

/* 设备清单（「没有设备」演示态下全部隐藏 ⇒ 空状态） */
function wearDevices() { return S.wear.rec.hidden === 'nodevice' ? [] : S.wear.devices; }
/* 单台设备当前的状态：d1 跟随记录页演示状态（保证三屏一致），其余固定 */
function wearDeviceState(d) {
  if (d.fixed) return { state:d.fixed.state, reason:d.fixed.reason, advisory:null };
  return { state:S.wear.rec.state, reason:S.wear.rec.reason, advisory:S.wear.rec.advisory };
}
/* 指标取值：非 READY 一律「—」，绝不显示冻结值（§9.0.4） */
function wearMetricValue(cap, state, d) {
  if (state !== 'READY' || !d) return null;
  if (cap === 'HEART_RATE') return '72';
  if (cap === 'SPO2') return '97';
  if (cap === 'BATTERY') return (d.batt == null ? null : String(d.batt));
  return null;
}
/* 设备侧提示（低电量 / 未佩戴）：只在已连接时出现 */
function wearAdvisory(adv) {
  if (!adv) return null;
  if (adv === 'lowbattery') return { text: tf('w_notice_lowbattery', 68), icon:'battery', cls:'warn' };
  if (adv === 'notworn') return { text: t('w_notice_notworn'), icon:'watchoff', cls:'warn' };
  return null;
}
/* 状态行（三屏共用的同一段） */
function wearStatusRow(state, reason, advisory) {
  var h = '<div class="w-status' + (state === 'UNAVAILABLE' ? ' bad' : '') + '">' +
    ic(wearStatusIcon(state), 'ic') + '<span>' + esc(wearStatusText(state, reason)) + '</span></div>';
  var a = wearAdvisory(advisory);
  if (a) h += '<div class="w-status ' + a.cls + '">' + ic(a.icon, 'ic') + '<span>' + esc(a.text) + '</span></div>';
  return h;
}
/* 指标块：数值 + 单位 + 标签；无值显示「—」 */
function wearMetricBlock(cap, state, d) {
  var meta = wearCapMeta(cap);
  var v = wearMetricValue(cap, state, d);
  var cls = v == null ? 'v none' : 'v';
  var label = cap === 'HEART_RATE' ? 'w_hr' : (cap === 'SPO2' ? 'w_spo2' : 'w_batt');
  return '<div class="m">' +
    '<div class="' + cls + '">' + (v == null ? t('w_none') : esc(v)) +
      (v == null || !meta.unit ? '' : '<span class="u">' + esc(t(meta.unit)) + '</span>') + '</div>' +
    '<div class="k">' + esc(t(label)) + '</div>' +
    '</div>';
}
/* 记录页 · 设备指标卡（§9.1）。没有设备 / 采集关闭 ⇒ 整块不画 */
function wearCard() {
  var devs = wearDevices();
  if (!devs.length) return '';
  if (!S.settings.wearcollect || S.wear.rec.hidden === 'collect') return '';
  var d = devs[0];
  var st = S.wear.rec.state;
  return '<div class="wearcard">' +
    '<div class="w-head">' + ic(wearStatusIcon(st), 'ic') +
      '<span class="nm">' + esc(d.name) + '</span></div>' +
    '<div class="w-line"></div>' +
    '<div class="w-metrics">' +
      wearMetricBlock('HEART_RATE', st, d) +
      wearMetricBlock('SPO2', st, d) +
      wearMetricBlock('BATTERY', st, d) +
    '</div>' +
    '<div class="w-line"></div>' +
    wearStatusRow(st, S.wear.rec.reason, S.wear.rec.advisory) +
    '</div>';
}
/* 记录页的「原型演示」条：走查 12 个状态 / 9 种不可用原因 */
function wearDemoBar() {
  var v = S.wear.rec.hidden
    ? 'OFF:' + S.wear.rec.hidden
    : (S.wear.rec.advisory
        ? 'READY:' + S.wear.rec.advisory
        : (S.wear.rec.reason ? 'UNAVAILABLE:' + S.wear.rec.reason : S.wear.rec.state));
  var groups = [
    ['连接状态', [
      ['IDLE', '未连接 / Not connected'],
      ['DISCOVERING', '扫描中 / Searching'],
      ['CONNECTING', '连接中 / Connecting'],
      ['SYNCING_CLOCK', '正在同步设备时间 / Syncing device time'],
      ['READY', '已连接可用 / Connected'],
      ['RECONNECTING', '重连中 / Reconnecting']
    ]],
    ['不可用（8 种原因）', [
      ['UNAVAILABLE:PERMISSION_MISSING', '未授权 / Permission missing'],
      ['UNAVAILABLE:ADAPTER_OFF', '蓝牙关闭 / Bluetooth off'],
      ['UNAVAILABLE:NOT_PAIRED', '未配对 / Not paired'],
      ['UNAVAILABLE:NOT_BOUND_TO_THIS_PHONE', '绑在别的手机 / Bound elsewhere'],
      ['UNAVAILABLE:HOST_OCCUPIED', '被别的 App 占用 / Host occupied'],
      ['UNAVAILABLE:DEVICE_NOT_POWERED', '设备不工作 / Not powered'],
      ['UNAVAILABLE:UNSUPPORTED', '协议不支持 / Unsupported'],
      ['UNAVAILABLE:NO_SUPPORTED_DRIVER', '没有驱动认领 / No driver claims it'],
      ['UNAVAILABLE:UNKNOWN', '原因未知 / Unknown']
    ]],
    ['设备提示', [
      ['READY:lowbattery', '低电量 / Low battery'],
      ['READY:notworn', '未佩戴 / Not worn']
    ]],
    ['整卡不画', [
      ['OFF:collect', '采集开关关闭 / Collection off'],
      ['OFF:nodevice', '没有设备 / No device']
    ]]
  ];
  var opts = groups.map(function (g) {
    return '<optgroup label="' + esc(g[0]) + '">' + g[1].map(function (o) {
      return '<option value="' + o[0] + '"' + (o[0] === v ? ' selected' : '') + '>' + o[1] + '</option>';
    }).join('') + '</optgroup>';
  }).join('');
  return '<div class="demo"><span class="lb">' + esc(t('w_demo')) + '</span>' +
    '<select id="wearStateSel">' + opts + '</select></div>';
}

/* ================= 页面 ================= */
var pages = {};

/* P-01 权限引导 */
pages.p01 = function () {
  var items = [
    ['loc', t('p01_loc'), t('p01_loc_d'), true],
    ['notif', t('p01_notif'), t('p01_notif_d'), false],
    ['sensor', t('p01_sensor'), t('p01_sensor_d'), false]
    // 媒体权限不在首启索取：只服务照片地图，进那个页面时按需申请（PRD §8.1 P-01）
  ];
  return '<div class="page">' +
    '<div class="pad" style="padding-top:34px;text-align:center">' +
      '<div style="width:64px;height:64px;margin:0 auto 14px;color:#2F80ED">' + ic('mtn') + '</div>' +
      '<div style="font-size:22px;font-weight:700">' + t('app') + '</div>' +
      '<div style="font-size:13px;color:var(--text-2);margin-top:6px">GoHiking</div>' +
    '</div>' +
    '<div class="sec-title">' + t('p01_t') + '</div>' +
    '<div class="hint" style="padding-bottom:12px">' + t('p01_s') + '</div>' +
    '<div class="card">' + items.map(function (it) {
      var on = S.perms[it[0]];
      return '<div class="rowline"><div class="lb"><div class="t">' + it[1] +
        (it[3] ? ' <span class="tag r" style="margin-left:4px">' + t('p01_need') + '</span>' : '') +
        '</div><div class="s">' + it[2] + '</div></div>' +
        '<button class="btn gray sm" data-act="perm" data-k="' + it[0] + '"' +
        (on ? ' disabled' : '') + '>' +
        (on ? ic('check') + t('allowed') : t('allow')) + '</button></div>';
    }).join('') + '</div>' +
    acts([{ label:t('p01_all'), act:'permall', cls:'pri' },
           { label:t('p01_skip'), go:'p02' }]) +
  '</div>';
};

/* P-02 首页地图 */
pages.p02 = function () {
  var hasPlan = S.routes.length > 0;
  var mk = [];
  if (hasPlan) {
    mk.push({t:'START', x:6, y:90, label:t('p03_start')});
    mk.push({t:'END', x:71, y:42, label:'大梧桐顶'});
  }
  if (S.rec.markers.length && S.page === 'p02') { /* 记录结束后回到首页不显示 */ }
  return '<div class="page">' +
    '<div class="map">' + contours() +
      '<svg class="lines" viewBox="0 0 100 100" preserveAspectRatio="none">' +
        (hasPlan ? poly(TRACK.slice(0, 11), '#2F80ED', 7, null) : '') +
        (hasPlan ? poly(TRACK.slice(10), '#1B4F9C', 7, '10 7') : '') +
      '</svg>' +
      POIS.map(function (p) {
        return '<div class="poilbl" style="left:' + p.x + '%;top:' + p.y + '%" data-act="poi" data-n="' +
          esc(L() === 'en' ? p.nEn : p.n) + '" data-x="' + p.x + '" data-y="' + p.y + '">' +
          esc(L() === 'en' ? p.nEn : p.n) + '</div>';
      }).join('') +
      mk.map(markerHTML).join('') + bluedot() +
      '<div class="searchbar"><div class="searchbox">' + ic('search') +
        '<input data-act="home-search" placeholder="' + t('p03_ph') + '" readonly></div>' +
        '<button class="mapbtn" data-go="p12" title="' + t('p12_t') + '">' + ic('img') + '</button></div>' +
      '<div class="mapbtns">' +
        '<button class="mapbtn" data-act="nop" title="layers">' + ic('layers') + '</button>' +
        '<button class="mapbtn" data-act="nop">' + ic('plus') + '</button>' +
        '<button class="mapbtn" data-act="nop">' + ic('locate') + '</button>' +
      '</div>' +
      '<div style="position:absolute;left:12px;bottom:16px;font-size:10px;color:#5A616B;' +
        'background:rgba(255,255,255,.86);padding:4px 8px;border-radius:6px">' + t('p02_hint') + '</div>' +
    '</div>' +
    '<div class="homebar">' +
      '<button class="btn pri" data-go="p19">' + ic('compass') + '<span>' + t('p02_blind') + '</span></button>' +
      '<button class="btn red" data-act="startrec">' + ic('play') + '<span>' + t('p02_rec') + '</span></button>' +
    '</div>' +
  '</div>';
};

/* P-03 选点页 */
var SUGG = [
  {n:'梧桐山', a:'广东省深圳市罗湖区 · 山峰', k:'poi', x:71, y:42},
  {n:'梧桐山村', a:'广东省深圳市罗湖区 · 村庄', k:'poi', x:6, y:90},
  {n:'泰山涧登山口', a:'距您 3.2 km · 登山口', k:'poi', x:34, y:72},
  {n:'梧桐山停车场', a:'距您 3.4 km · 停车场', k:'poi', x:13, y:85},
  {n:'好汉坡', a:'距您 5.8 km · 陡坡路段', k:'poi', x:59, y:51},
  {n:'M364 路', a:'公交线路', k:'bus', x:0, y:0},
  {n:'梧桐', a:'常用搜索词', k:'kw', x:0, y:0}
];
pages.p03 = function () {
  var p = S.plan;
  var q = p.q.trim();
  var list = q ? SUGG.filter(function (s) { return s.n.indexOf(q) >= 0 || s.a.indexOf(q) >= 0; }) : SUGG.slice(0, 4);
  var cur = p.picking === 'start' ? p.start : p.end;
  var mk = [];
  if (p.start) mk.push({t:'START', x:p.start.x, y:p.start.y, label:t('p03_start')});
  if (p.end) mk.push({t:'END', x:p.end.x, y:p.end.y, label:t('p03_end')});
  if (p.start && p.end) {
    mk = [];
    mk.push({t:'START', x:p.start.x, y:p.start.y, label:t('p03_start')});
    mk.push({t:'END', x:p.end.x, y:p.end.y, label:t('p03_end')});
  }
  return '<div class="page">' +
    appbar(t('p03_t'), '<button class="iconbtn" data-act="swap">' + ic('refresh') + '</button>', 'p07') +
    '<div class="map">' + contours() +
      '<svg class="lines" viewBox="0 0 100 100" preserveAspectRatio="none">' +
        (p.start && p.end ? poly([[p.start.x, p.start.y], [p.end.x, p.end.y]], '#2F80ED', 6, '8 6') : '') +
      '</svg>' +
      POIS.map(function (o) {
        return '<div class="poilbl" style="left:' + o.x + '%;top:' + o.y + '%" data-act="poi" data-n="' +
          esc(L() === 'en' ? o.nEn : o.n) + '" data-x="' + o.x + '" data-y="' + o.y + '">' +
          esc(L() === 'en' ? o.nEn : o.n) + '</div>';
      }).join('') +
      mk.map(markerHTML).join('') + bluedot() +
      '<div class="searchbar"><div class="searchbox">' + ic('search') +
        '<input id="q" value="' + esc(p.q) + '" placeholder="' + t('p03_ph') +
        '" data-act="q" autocomplete="off"></div></div>' +
      (q ? '<div class="sugg">' + (list.length ? list.map(function (s) {
            var kind = s.k === 'poi' ? '<span class="tag b">' + t('p03_tip_poi') + '</span>'
                     : s.k === 'bus' ? '<span class="tag n">' + t('p03_tip_bus') + '</span>'
                     : '<span class="tag o">' + t('p03_tip_kw') + '</span>';
            return '<div class="si" data-act="pickpoi" data-x="' + s.x + '" data-y="' + s.y +
              '" data-n="' + esc(s.n) + '">' + ic(s.k === 'bus' ? 'warn' : 'locate') +
              '<div><div class="n">' + esc(s.n) + '</div><div class="a">' + esc(s.a) + '</div></div>' +
              '<span class="k">' + kind + '</span></div>';
          }).join('') : '<div class="si"><div><div class="n">' + t('p05_need') +
              '</div><div class="a">' + t('p03_manual') + '</div></div></div>') + '</div>' : '') +
      '<div class="mapbtns"><button class="mapbtn" data-act="nop">' + ic('locate') + '</button></div>' +
      '<div class="pickbar">' +
        '<div class="seg" style="margin-bottom:10px">' +
          '<button class="' + (p.picking === 'start' ? 'on' : '') + '" data-act="pickmode" data-v="start">' +
            t('p03_start') + '</button>' +
          '<button class="' + (p.picking === 'end' ? 'on' : '') + '" data-act="pickmode" data-v="end">' +
            t('p03_end') + '</button>' +
        '</div>' +
        '<div class="pt">' + (p.picking === 'start' ? t('p03_start') : t('p03_end')) + ' · ' + t('p03_pick') + '</div>' +
        '<div class="pv">' + (cur ? esc(cur.n) : '<span style="color:var(--text-3)">—</span>') + '</div>' +
        '<div style="display:flex;gap:8px">' +
          '<button class="btn gray sm" data-act="useloc">' + ic('locate') + t('p03_cur') + '</button>' +
          '<button class="btn pri sm" style="flex:1" data-act="torec">' + t('p03_next') + '</button>' +
        '</div>' +
        '<div style="margin-top:8px;text-align:center"><button class="btn ghost sm" data-act="tomanual">' +
          t('p04_manual') + '</button></div>' +
      '</div>' +
    '</div>' +
  '</div>';
};

/* P-04 推荐列表 */
pages.p04 = function () {
  var cands = [
    {k:'p04_a', d:8456, m:146, a:650, diff:'MODERATE'},
    {k:'p04_b', d:7120, m:132, a:742, diff:'HARD'},
    {k:'p04_c', d:10240, m:175, a:498, diff:'MODERATE'}
  ];
  var sel = S.plan.sel;
  return '<div class="page">' +
    appbar(t('p04_t'), '', 'p03') +
    '<div class="map fixed" style="height:190px">' + contours() +
      '<svg class="lines" viewBox="0 0 100 100" preserveAspectRatio="none">' +
        poly(TRACK.slice(0, 11), '#2F80ED', sel === 0 ? 7 : 4, null) +
        poly(TRACK.slice(10), '#1B4F9C', sel === 0 ? 7 : 4, '9 6') +
        poly([[6,90],[10,80],[20,74],[30,66],[42,58],[55,50],[68,44],[71,42]], '#93B4E8', 4, null) +
        poly([[6,90],[8,88],[14,86],[22,84],[30,80],[38,78],[46,74],[54,68],[62,60],[68,50],[71,42]],
             '#B9CBD8', 4, null) +
      '</svg>' + bluedot() +
    '</div>' +
    '<div class="hint">' + t('p04_src') + '</div>' +
    '<div style="padding:10px 12px 4px">' + cands.map(function (c, i) {
      var on = i === sel;
      return '<div class="card" style="margin:0 0 10px;border:2px solid ' +
        (on ? 'var(--primary)' : 'transparent') + ';cursor:pointer" data-act="selcand" data-i="' + i + '">' +
        '<div class="rowline"><div class="lb"><div class="t">' + t(c.k) +
          ' <span class="tag ' + (c.diff === 'HARD' ? 'o' : 'g') + '" style="margin-left:6px">' + dif(c.diff) + '</span>' +
        '</div>' +
        '<div class="kv" style="display:flex;gap:14px;font-size:12px;color:var(--text-2);margin-top:6px">' +
          '<span>' + t('p04_dist') + ' <b style="color:var(--text)">' + fmtDist(c.d) + '</b></span>' +
          '<span>' + t('p04_est') + ' <b style="color:var(--text)">' + fmtDurShort(c.m * 60) + '</b></span>' +
          '<span>' + t('p04_asc') + ' <b style="color:var(--text)">' + fmtAltN(c.a) + ' ' + altUnit() + '</b>' +
            ' <span style="color:var(--text-2)">' + t('p04_est_tag') + '</span></span>' +
        '</div></div>' +
        (on ? '<span style="color:var(--primary)">' + ic('check') + '</span>' : '') +
        '</div></div>';
    }).join('') + '</div>' +
    acts([{ label:t('p04_manual'), act:'tomanual' },
           { label:t('p04_re'), act:'nop', icon:'refresh' },
           { label:t('p04_choose'), go:'p06', cls:'pri' }]) +
  '</div>';
};

/* P-05 手动打途经点 */
pages.p05 = function () {
  var wps = S.plan.wps;
  var pts = wps.length ? wps : [];
  return '<div class="page">' +
    appbar(t('p05_t'), '', 'p03') +
    '<div class="map">' + contours() +
      '<svg class="lines" viewBox="0 0 100 100" preserveAspectRatio="none">' +
        (pts.length > 1 ? poly(pts, '#2F80ED', 6, S.plan.snap === 'straight' ? '9 6' : null) : '') +
      '</svg>' +
      '<div data-act="addwp" style="position:absolute;inset:0;z-index:1"></div>' +
      wps.map(function (w, i) { return markerHTML({t:'WP', x:w.x, y:w.y, n:i + 1}); }).join('') +
      '<div class="mapbtns"><button class="mapbtn" data-act="nop">' + ic('locate') + '</button></div>' +
      '<div class="pickbar">' +
        '<div class="pt">' + t('p05_hint') + '</div>' +
        '<div class="pv">' + t('p05_n') + ' ' + wps.length + ' / 50' +
          (L() === 'en' ? '' : ' 个') + '</div>' +
        '<div class="seg" style="margin-bottom:10px">' +
          '<button class="' + (S.plan.snap === 'straight' ? 'on' : '') + '" data-act="snap" data-v="straight">' +
            t('p05_straight') + '</button>' +
          '<button class="' + (S.plan.snap === 'snap' ? 'on' : '') + '" data-act="snap" data-v="snap">' +
            t('p05_snap') + '</button>' +
        '</div>' +
        '<div style="display:flex;gap:8px">' +
          '<button class="btn gray sm" data-act="undowp"' + (wps.length ? '' : ' disabled') + '>' +
            ic('refresh') + t('p05_undo') + '</button>' +
          '<button class="btn pri sm" style="flex:1" data-act="finishwp"' + (wps.length >= 2 ? '' : ' disabled') + '>' +
            t('p05_finish') + '</button>' +
        '</div>' +
      '</div>' +
    '</div>' +
  '</div>';
};

/* P-06 保存计划 */
pages.p06 = function () {
  var p = S.plan;
  var name = p.name || (p.end ? p.end.n : '梧桐山');
  return '<div class="page">' +
    appbar(t('p06_t'), '', 'p04') +
    '<div class="pad">' +
      '<div class="sec-title" style="padding:6px 2px 6px">' + t('p06_name') + '</div>' +
      '<input class="inp" id="pname" value="' + esc(name) + '" data-act="pname">' +
      '<div class="sec-title" style="padding:16px 2px 6px">' + t('p06_note') + '</div>' +
      '<textarea class="inp" id="pnote" data-act="pnote" placeholder="' +
        (L() === 'en' ? 'e.g. Up via Taishanjian, summit via HaohanPo' : '从梧桐山村上山，好汉坡登顶') + '">' +
        esc(p.note) + '</textarea>' +
      '<div class="sec-title" style="padding:16px 2px 6px">' + t('p06_sum') + '</div>' +
      '<div class="card" style="margin:0">' +
        '<div class="rowline"><div class="lb"><div class="t">' + t('p11_out') + '</div></div>' +
          '<div class="vl">4.31 km · ' + fmtAltN(625) + ' ' + altUnit() + ' ' +
          '<span style="color:var(--text-2)">' + t('p04_est_tag') + '</span> · 1h16m</div></div>' +
        '<div class="rowline"><div class="lb"><div class="t">' + t('p11_ret') + '</div></div>' +
          '<div class="vl">4.05 km · ' + fmtAltN(600) + ' ' + altUnit() + ' ' +
          '<span style="color:var(--text-2)">' + t('p04_est_tag') + '</span> · 1h10m</div></div>' +
        '<div class="rowline"><div class="lb"><div class="t">' + t('p04_diff') + '</div></div>' +
          '<div class="vl"><span class="tag g">' + dif('MODERATE') + '</span></div></div>' +
      '</div>' +
    '</div>' +
    acts([{ label:t('save'), act:'saveroute', cls:'pri' }]) +
  '</div>';
};

/* P-07 计划线路列表 */
pages.p07 = function () {
  if (!S.routes.length) {
    return '<div class="page">' + appbar(t('p07_t'), '<button class="iconbtn" data-go="p03">' +
      ic('plus') + '</button>') +
      '<div class="empty"><div class="ic">' + ic('route') + '</div>' +
      '<div class="t">' + t('p07_empty_t') + '</div><div class="d">' + t('p07_empty_d') + '</div>' +
      '<div style="margin-top:22px"><button class="btn pri" data-go="p03">' + ic('plus') + t('p07_new') + '</button></div>' +
      '</div></div>';
  }
  return '<div class="page">' +
    appbar(t('p07_t'), '<button class="iconbtn" data-go="p03">' + ic('plus') + '</button>') +
    '<div style="padding:12px"><button class="btn pri block" data-go="p03">' + ic('plus') + t('p07_new') + '</button></div>' +
    '<div class="card">' + S.routes.map(function (r, i) {
      return '<div class="list-item" data-act="openroute" data-i="' + i + '">' +
        '<div class="thumb"><svg viewBox="0 0 100 100" preserveAspectRatio="none">' +
          '<path d="M8 92 L30 74 L48 62 L62 50 L74 42 L88 52" fill="none" stroke="#2F80ED" ' +
          'stroke-width="7" stroke-linecap="round" vector-effect="non-scaling-stroke"/>' +
          '<path d="M74 42 L86 56 L92 70" fill="none" stroke="#1B4F9C" stroke-width="7" ' +
          'stroke-dasharray="9 7" stroke-linecap="round" vector-effect="non-scaling-stroke"/></svg></div>' +
        '<div class="main"><div class="nm">' + esc(nm(r)) + '</div>' +
        '<div class="sub">' + r.created + '</div>' +
        '<div class="kv"><span>' + t('p04_dist') + ' <b>' + fmtDist(r.dist) + '</b></span>' +
        '<span>' + t('p04_asc') + ' <b>' + fmtAltN(r.asc) + ' ' + altUnit() + '</b>' +
          ' <span style="color:var(--text-2)">' + t('p04_est_tag') + '</span></span>' +
        '<span>' + t('p04_diff') + ' <b>' + dif(r.diff) + '</b></span></div></div>' +
        ic('chevR', 'chev') + '</div>';
    }).join('') + '</div>' +
  '</div>';
};

/* P-08 记录页 */
pages.p08 = function () {
  var r = S.rec;
  var prog = Math.min(1, r.sec / 2400);
  var cut = Math.max(2, Math.round(TRACK.length * (0.15 + prog * 0.85)));
  var pts = TRACK.slice(0, cut);
  var alertOn = S.settings.alert;
  return '<div class="page">' +
    '<div class="appbar">' +
      '<button class="iconbtn" data-act="backrec">' + ic('back') + '</button>' +
      '<span>' + esc(r.name) + '</span><span class="sp"></span>' +
      '<span class="tag ' + (alertOn ? 'b' : 'n') + '" data-act="togglealert" style="cursor:pointer">' +
        t('p08_alert') + ': ' + (alertOn ? t('p08_on') : t('p08_off')) + '</span>' +
    '</div>' +
    '<div class="map">' + contours() +
      '<svg class="lines" viewBox="0 0 100 100" preserveAspectRatio="none">' +
        poly(TRACK.slice(0, 11), '#2F80ED', 6, null) +
        poly(pts, '#E24B4A', 7, null) +
      '</svg>' +
      POIS.map(function (o) {
        return '<div class="poilbl" style="left:' + o.x + '%;top:' + o.y + '%">' +
          esc(L() === 'en' ? o.nEn : o.n) + '</div>';
      }).join('') +
      r.markers.map(function (m) { return markerHTML({t:m.t, x:m.x, y:m.y, n:m.n}); }).join('') +
      '<div class="mk" style="left:' + pts[pts.length - 1][0] + '%;top:' + pts[pts.length - 1][1] + '%">' +
        '<i class="dot" style="background:#E24B4A;width:14px;height:14px"></i></div>' +
      '<div class="mapbtns"><button class="mapbtn" data-act="nop">' + ic('locate') + '</button></div>' +
      (r.paused ? '<div style="position:absolute;top:14px;left:50%;transform:translateX(-50%);' +
        'background:rgba(27,31,36,.86);color:#fff;padding:6px 14px;border-radius:999px;font-size:12px;z-index:8">' +
        t('p08_paused') + '</div>' : '') +
    '</div>' +
    '<div class="recstats">' +
      '<div class="grid">' +
        '<div class="cell"><div class="big" id="rDist">' + (r.dist / 1000).toFixed(2) + '</div>' +
          '<div class="cap">' + t('p08_dist') + ' (' + t('km') + ')</div></div>' +
        '<div class="cell"><div class="big" id="rTime">' + fmtDur(r.sec) + '</div>' +
          '<div class="cap">' + t('p08_time') + '</div></div>' +
      '</div>' +
      '<div class="div"></div>' +
      '<div class="grid2">' +
        '<div class="cell"><div class="big" id="rAlt">' + fmtAltN(r.alt) +
          '<span style="font-size:11px;color:var(--text-2)"> ' + altUnit() + '</span></div>' +
          '<div class="cap">' + t('p08_alt') +
          (S.settings.ualt === 'm' ? ' <span class="tag o" style="font-size:9px">' + t('p08_gps') + '</span>' : '') +
          '</div></div>' +
        '<div class="cell"><div class="big" id="rAsc">+' + fmtAltN(r.asc) + '</div>' +
          '<div class="cap">' + t('p08_asc') + '</div></div>' +
        '<div class="cell"><div class="big" id="rSteps">' + r.steps + '</div>' +
          '<div class="cap">' + t('p08_steps') + '</div></div>' +
      '</div>' +
    '</div>' +
    /* 设备指标卡（§9.1）：没有设备 / 采集关闭 ⇒ 整块不画；下面那行是原型演示条 */
    wearCard() +
    wearDemoBar() +
    '<div class="recctrl">' +
      '<button data-act="mark">' + ic('drop') + '<span>' + t('p08_mark') + '</span></button>' +
      '<button class="main" data-act="pause">' + ic(r.paused ? 'play' : 'pause') +
        '<span>' + (r.paused ? t('p08_resume') : t('p08_pause')) + '</span></button>' +
      '<button data-act="summit">' + ic('flag') + '<span>' + t('p08_summit') + '</span></button>' +
      '<button class="stop" data-act="stoprec">' + ic('stop') + '<span>' + t('p08_stop') + '</span></button>' +
    '</div>' +
  '</div>';
};

/* P-09 记录保存 */
pages.p09 = function () {
  var r = S.rec;
  return '<div class="page">' +
    appbar(t('p09_t'), '', 'p08') +
    '<div class="pad">' +
      '<div class="card" style="margin:0 0 14px">' +
        '<div class="summary">' +
          '<div class="c"><div class="v">' + (r.dist / 1000).toFixed(2) + '</div><div class="k">' + t('km') + '</div></div>' +
          '<div class="c"><div class="v">' + fmtDur(r.sec).slice(0, 5) + '</div><div class="k">' + t('p08_time') + '</div></div>' +
          '<div class="c"><div class="v">+' + fmtAltN(r.asc) + '</div><div class="k">' + t('p08_asc') + '</div></div>' +
          '<div class="c"><div class="v">' + r.steps + '</div><div class="k">' + t('p08_steps') + '</div></div>' +
        '</div>' +
      '</div>' +
      '<div class="sec-title" style="padding:6px 2px 6px">' + t('p09_name') + '</div>' +
      '<input class="inp" value="' + esc(r.name) + '" data-act="rname">' +
      '<div class="sec-title" style="padding:16px 2px 6px">' + t('p09_note') + '</div>' +
      '<textarea class="inp" data-act="rnote"></textarea>' +
    '</div>' +
    acts([{ label:t('p09_discard'), act:'discard' },
           { label:t('save'), act:'savetrip', cls:'pri' }]) +
  '</div>';
};

/* P-10 运动记录列表 */
pages.p10 = function () {
  if (!S.trips.length) {
    return '<div class="page">' + appbar(t('p10_t')) +
      '<div class="empty"><div class="ic">' + ic('mtn') + '</div>' +
      '<div class="t">' + t('p10_empty_t') + '</div><div class="d">' + t('p10_empty_d') + '</div>' +
      '<div style="margin-top:22px"><button class="btn pri" data-go="p02">' + ic('play') + t('p02_rec') + '</button></div>' +
      '</div></div>';
  }
  var tot = S.trips.reduce(function (a, x) {
    a.d += x.dist; a.t += x.dur; a.a += x.asc; return a; }, {d:0,t:0,a:0});
  return '<div class="page">' + appbar(t('p10_t')) +
    '<div class="card" style="margin:12px"><div class="summary">' +
      '<div class="c"><div class="v">' + S.trips.length + '</div><div class="k">' + t('p10_tt') + ' ' + t('p10_times') + '</div></div>' +
      '<div class="c"><div class="v">' + (tot.d / 1000).toFixed(1) + '</div><div class="k">' + t('km') + '</div></div>' +
      '<div class="c"><div class="v">' + Math.round(tot.t / 3600) + 'h</div><div class="k">' + t('p08_time') + '</div></div>' +
      '<div class="c"><div class="v">' + fmtAltN(tot.a) + '</div><div class="k">' + t('p08_asc') + '</div></div>' +
    '</div></div>' +
    '<div class="card">' + S.trips.map(function (x, i) {
      return '<div class="list-item" data-act="opentrip" data-i="' + i + '">' +
        '<div class="thumb">' + miniTrack() + '</div>' +
        '<div class="main"><div class="nm">' + esc(nm(x)) + '</div>' +
        '<div class="sub">' + x.date + '</div>' +
        '<div class="kv"><span>' + fmtDurShort(x.dur) + '</span><span>' + fmtDist(x.dist) + '</span>' +
        '<span>' + x.steps + ' ' + t('step') + '</span><span>+' + fmtAltN(x.asc) + ' ' + altUnit() + '</span></div>' +
        '</div>' + ic('chevR', 'chev') + '</div>';
    }).join('') + '</div>' +
  '</div>';
};

/* P-11 记录详情 */
pages.p11 = function () {
  var x = S.cur || SAMPLE;
  var tab = S.tab11;
  var body = '';
  if (tab === 'ov') {
    body = '<div class="card" style="margin:12px"><div class="statgrid">' +
      [[fmtDist(x.dist), t('p08_dist')], [fmtDur(x.dur), t('p08_time')],
       [fmtDur(x.moving), t('p11_moving')], [fmtDur(x.paused), t('p11_pause')],
       ['+' + fmtAltN(x.asc), t('p08_asc')], ['-' + fmtAltN(x.desc), t('p11_desc')],
       [fmtAltN(x.max), t('p11_max')], [fmtAltN(x.min), t('p11_min')],
       [(x.dist / x.moving * 3.6).toFixed(1) + ' km/h', t('p11_avgspd')],
       [Math.round(x.moving / (x.dist / 1000) / 60) + ':' + String(Math.round(x.moving / (x.dist / 1000) % 60)).padStart(2, '0') + '/km', t('p11_pace')],
       [x.steps, t('p08_steps')], [x.kcal + ' ' + t('kcal'), t('p11_cal')]
      ].map(function (c) {
        return '<div class="c"><div class="v">' + c[0] + '</div><div class="k">' + c[1] + '</div></div>';
      }).join('') + '</div></div>' +
      /* 健康数据（没有健康数据 ⇒ 整块不画） */
      healthBlock(x) +
      '<div class="sec-title">' + t('p11_out') + ' / ' + t('p11_ret') + '</div>' +
      '<div class="card"><div class="rowline"><div class="lb"><div class="t">' +
        '<span class="tag b">' + t('p11_out') + '</span></div></div>' +
        '<div class="vl">' + fmtDist(x.out.d) + ' · +' + fmtAltN(x.out.a) + ' ' + altUnit() +
        ' · ' + fmtDurShort(x.out.t) + '</div></div>' +
      '<div class="rowline"><div class="lb"><div class="t"><span class="tag b" style="background:#DCE6F7;color:#1B4F9C">' +
        t('p11_ret') + '</span></div></div>' +
        '<div class="vl">' + fmtDist(x.ret.d) + ' · -' + fmtAltN(x.ret.de) + ' ' + altUnit() +
        ' · ' + fmtDurShort(x.ret.t) + '</div></div></div>' +
      '<div class="sec-title">' + t('p11_src_alt') + ' / ' + t('p11_src_step') + '</div>' +
      '<div class="card"><div class="rowline"><div class="lb"><div class="t">' + t('p11_src_alt') + '</div></div>' +
        '<div class="vl"><span class="tag g">' + x.altSrc + '</span></div></div>' +
      '<div class="rowline"><div class="lb"><div class="t">' + t('p11_src_step') + '</div></div>' +
        '<div class="vl"><span class="tag b">' + x.stepSrc + '</span></div></div></div>';
  } else if (tab === 'ch') {
    var vals = [];
    for (var i = 0; i <= 60; i++) {
      var f = i / 60;
      vals.push(120 + 824 * Math.sin(Math.PI * Math.pow(f, 0.82)) * (1 - f * 0.06));
    }
    var pk = Math.max.apply(null, vals), pi = vals.indexOf(pk);
    var W = 340, H = 130, maxA = 950;
    var d = vals.map(function (v, i) {
      return (i ? 'L' : 'M') + (i / 60 * W).toFixed(1) + ' ' + (H - v / maxA * H).toFixed(1);
    }).join(' ');
    body = '<div class="sec-title">' + t('p11_altchart') + '</div>' +
      '<div class="card"><div class="chartbox"><svg viewBox="0 0 ' + W + ' ' + (H + 18) + '">' +
        '<defs><linearGradient id="ag" x1="0" y1="0" x2="0" y2="1">' +
        '<stop offset="0" stop-color="#2F80ED" stop-opacity=".26"/>' +
        '<stop offset="1" stop-color="#2F80ED" stop-opacity="0"/></linearGradient></defs>' +
        '<path d="' + d + ' L ' + W + ' ' + H + ' L 0 ' + H + ' Z" fill="url(#ag)"/>' +
        '<path d="' + d + '" fill="none" stroke="#2F80ED" stroke-width="2.2" stroke-linejoin="round"/>' +
        '<circle cx="' + (W * pi / 60).toFixed(1) + '" cy="' + (H - pk / maxA * H).toFixed(1) +
        '" r="4" fill="#fff" stroke="#E24B4A" stroke-width="2.4"/>' +
        '<text x="4" y="' + (H + 14) + '" font-size="10" fill="#9CA3AF">0 km</text>' +
        '<text x="' + (W - 34) + '" y="' + (H + 14) + '" font-size="10" fill="#9CA3AF">' +
          (x.dist / 1000).toFixed(1) + ' km</text>' +
        '<text x="4" y="12" font-size="10" fill="#9CA3AF">' + fmtAltN(Math.round(pk)) + '</text>' +
      '</svg></div>' +
      '<div class="chartlg"><span><i style="background:#2F80ED"></i>' + t('p08_alt') + '</span>' +
      '<span><i style="background:#E24B4A"></i>' + fmtAltN(Math.round(pk)) + ' ' + altUnit() + ' @ ' +
        (x.dist / 1000 * pi / 60).toFixed(1) + ' km</span></div>' +
      '</div>';
  } else if (tab === 'sp') {
    var rows = '';
    for (var k = 1; k <= 8; k++) {
      var gain = [82, 146, 118, 96, 74, 58, 31, 15][k - 1] || 0;
      var dur = [1320, 1485, 1240, 1510, 1180, 1420, 980, 845][k - 1] || 0;
      rows += '<tr><td>' + k + ' km</td><td>' + fmtDur(dur) + '</td><td>' +
        Math.floor(dur / 60) + ':' + String(dur % 60).padStart(2, '0') + '/km</td><td>+' + gain + '</td></tr>';
    }
    body = '<div class="sec-title">' + t('p11_splits') + '</div><div class="card">' +
      '<table class="splittable"><thead><tr><th>' + t('p08_dist') + '</th><th>' + t('p08_time') +
      '</th><th>' + t('p11_pace') + '</th><th>' + t('p08_asc') + '</th></tr></thead><tbody>' +
      rows + '</tbody></table></div>';
  } else if (tab === 'mk') {
    var ICN = { SUMMIT:'flag', ALERT_ASCENT:'up', ALERT_DESCENT:'down', ALERT_DISTANCE:'route', MANUAL:'drop' };
    var CLR = { SUMMIT:'r', ALERT_ASCENT:'g', ALERT_DESCENT:'o', ALERT_DISTANCE:'b', MANUAL:'o' };
    var LB = { SUMMIT:{zh:'登顶点',en:'Summit'}, ALERT_ASCENT:{zh:'海拔提醒 · 爬升',en:'Altitude · ascent'},
               ALERT_DESCENT:{zh:'海拔提醒 · 下降',en:'Altitude · descent'},
               ALERT_DISTANCE:{zh:'距离提醒',en:'Distance alert'}, MANUAL:{zh:'手动标记',en:'Manual'} };
    body = '<div class="card">' + x.markers.map(function (m) {
      return '<div class="rowline"><div class="lb"><div class="t">' +
        '<span class="tag ' + CLR[m.t] + '">' + LB[m.t][L()] + '</span> ' +
        (m.note ? esc(m.note) : '#' + m.n) + '</div>' +
        '<div class="s">' + m.ts + ' · ' + t('p08_alt') + ' ' + fmtAltN(m.alt) + ' ' + altUnit() +
        (m.extra ? ' · ' + m.extra : '') + '</div></div>' +
        '<span style="color:var(--text-3)">' + ic(ICN[m.t]) + '</span></div>';
    }).join('') + '</div>';
  } else {
    body = '<div class="sec-title">' + t('p11_ph') + '</div><div class="card"><div class="photostrip">' +
      photoStrip(0) + '</div></div>' +
      '<div class="hint">' + (L() === 'en' ? 'Photos taken during this trip (±30 min, within 500 m of the track).'
        : '本次记录期间拍摄的照片（时间 ±30 分钟，位置在轨迹 500m 范围内）。') + '</div>';
  }
  return '<div class="page">' +
    appbar(nm(x), '<button class="iconbtn" data-act="nop">' + ic('dots') + '</button>', 'p10') +
    '<div class="map fixed" style="height:170px">' + contours() +
      '<svg class="lines" viewBox="0 0 100 100" preserveAspectRatio="none">' + poly(TRACK, '#E24B4A', 7, null) + '</svg>' +
      markerHTML({t:'SUMMIT', x:71, y:42}) + markerHTML({t:'ALERT_ASCENT', x:47, y:62}) +
      markerHTML({t:'ALERT_DISTANCE', x:27, y:76}) + markerHTML({t:'MANUAL', x:20, y:81}) +
      markerHTML({t:'ALERT_DESCENT', x:60, y:52}) +
    '</div>' +
    '<div class="tabs">' +
      [['ov', t('p11_ov')], ['ch', t('p11_ch')], ['sp', t('p11_sp')], ['mk', t('p11_mk')], ['ph', t('p11_ph')]]
      .map(function (b) {
        return '<button class="' + (tab === b[0] ? 'on' : '') + '" data-act="tab11" data-v="' + b[0] + '">' +
          b[1] + '</button>';
      }).join('') +
    '</div>' +
    '<div style="padding-bottom:8px">' + body + '</div>' +
    acts([{ label:t('exp'), go:'p16', cls:'pri', icon:'exp' },
           { label:t('share'), act:'nop', icon:'share' },
           { label:t('rename'), act:'nop', icon:'edit' },
           { label:t('del'), act:'nop', icon:'trash' }]) +
  '</div>';
};

/* P-12 照片地图 */
pages.p12 = function () {
  return '<div class="page">' +
    appbar(t('p12_t'), '<button class="iconbtn" data-act="nop">' + ic('filter') + '</button>', 'p02') +
    '<div class="map">' + contours() +
      '<svg class="lines" viewBox="0 0 100 100" preserveAspectRatio="none">' + poly(TRACK, '#E24B4A', 5, null) + '</svg>' +
      CLUSTERS.map(function (c, i) {
        var sz = c.n >= 50 ? 40 : c.n >= 10 ? 34 : 28;
        return '<div class="cluster' + (i === 3 ? ' s2' : '') + '" style="left:' + c.x + '%;top:' + c.y +
          '%;width:' + sz + 'px;height:' + sz + 'px;font-size:' + (sz >= 38 ? 13 : 11) + 'px" ' +
          'data-act="opencluster" data-i="' + i + '">' + c.n + '</div>';
      }).join('') +
      '<div class="mapbtns"><button class="mapbtn" data-act="nop">' + ic('layers') + '</button>' +
      '<button class="mapbtn" data-act="nop">' + ic('locate') + '</button></div>' +
      '<div style="position:absolute;left:12px;bottom:16px;font-size:10px;color:#5A616B;' +
        'background:rgba(255,255,255,.86);padding:4px 8px;border-radius:6px">' +
        (L() === 'en' ? 'WGS-84 → GCJ-02 converted' : '已由 WGS-84 转为 GCJ-02') + '</div>' +
    '</div>' +
  '</div>';
};

/* P-13 全屏媒体查看器 */
pages.p13 = function () {
  var i = S.selPhoto;
  return '<div class="viewer">' +
    '<div class="vt"><button class="iconbtn" data-go="p12">' + ic('back') + '</button>' +
      '<span>' + (i + 1) + ' / 14</span><span class="sp"></span>' +
      '<button class="iconbtn" data-act="nop">' + ic('share') + '</button></div>' +
    '<div class="vm"><div style="width:100%;aspect-ratio:3/4;max-height:100%;border-radius:8px;' +
      'background:linear-gradient(150deg,' + gradOf(i) + ')"></div></div>' +
    '<div class="vb">' +
      '<button class="iconbtn" data-act="prevph">' + ic('back') + '</button>' +
      '<button class="btn gray" data-act="nop">' + ic('map') + t('p13_map') + '</button>' +
      '<button class="iconbtn" data-act="nextph">' + ic('chevR') + '</button>' +
    '</div>' +
  '</div>';
};

/* P-14 设置 */
var SETCFG = [
  { g:'g_general', items:[
    {k:'lang', type:'sel', label:'s_lang', opts:'s_lang_v'} ]},
  { g:'g_alert', items:[
    {k:'alert', type:'sw', label:'s_alert'},
    {k:'voice', type:'sw', label:'s_voice'},
    {k:'dalert', type:'sw', label:'s_dalert'},
    {k:'dval', type:'num', label:'s_dval', min:50, max:5000, step:50, unit:'m'},
    {k:'aalert', type:'sw', label:'s_aalert'},
    {k:'aval', type:'num', label:'s_aval', min:10, max:1000, step:10, unit:'m'},
    {k:'vibe', type:'sw', label:'s_vibe'} ]},
  { g:'g_rec', items:[
    {k:'locmode', type:'sel', label:'s_locmode', opts:'s_locmode_v'},
    {k:'autopause', type:'sw', label:'s_autopause'},
    {k:'screenon', type:'sw', label:'s_screenon'},
    {k:'bg', type:'sw', label:'s_bg'} ]},
  { g:'g_unit', items:[
    {k:'udist', type:'sel', label:'s_udist', opts:'s_udist_v'},
    {k:'ualt', type:'sel', label:'s_ualt', opts:'s_ualt_v'},
    {k:'pace', type:'sel', label:'s_pace', opts:'s_pace_v'} ]},
  { g:'g_map', items:[
    {k:'maptype', type:'sel', label:'s_maptype', opts:'s_maptype_v'},
    {k:'lw', type:'sel', label:'s_lw', opts:'s_lw_v'},
    {k:'photocl', type:'sw', label:'s_photocl'} ]},
  { g:'g_data', items:[
    {k:'crs', type:'sel', label:'s_crs', opts:'s_crs_v'},
    {k:'gpx', type:'sel', label:'s_gpx', opts:'s_gpx_v'},
    {k:'media', type:'sw', label:'s_media'},
    {k:'cksum', type:'sw', label:'s_cksum'},
    {k:'conflict', type:'sel', label:'s_conflict', opts:'s_conflict_v'},
    {k:'expsingle', type:'btn', label:'s_expsingle', go:'p16'},
    {k:'expzip', type:'btn', label:'s_expzip', go:'p16'},
    {k:'impbtn', type:'btn', label:'s_impbtn', go:'p17'} ]},
  /* 健康设备（可穿戴接入层 §9.2 / §9.6）：设备管理入口 + 隐私分组 */
  { g:'g_wear', items:[
    {k:'weardev', type:'link', label:'w_group', desc:'w_entry_desc', go:'p22'} ]},
  { g:'g_privacy', items:[
    {k:'wearcollect', type:'sw', label:'w_priv_collect', desc:'w_priv_collect_d', descOff:'w_priv_collect_off'},
    {k:'wearSave', type:'sw', label:'w_priv_save', desc:'w_priv_save_d', descOff:'w_priv_save_off',
     need:'wearcollect', needHint:'w_priv_save_need'},
    {k:'wearident', type:'note', label:'w_priv_ident', desc:'w_priv_ident_d'} ]},
  /* 「关于」组已迁到「我的」页（P-21，v0.6.2）；末组改「其他」，只留「恢复默认」 */
  { g:'g_other', items:[
    {k:'reset', type:'act', label:'s_reset', act:'resetdefault'} ]}
];

/* P-14 设置 */
pages.p14 = function () {
  var html = '';
  SETCFG.forEach(function (grp) {
    html += '<div class="sec-title">' + t(grp.g) + '</div><div class="card">';
    grp.items.forEach(function (it) {
      /* 入口行（link）：整行可点，右侧只放箭头 */
      var rowAttr = it.type === 'link' ? ' data-go="' + it.go + '" style="cursor:pointer"' : '';
      /* 从属开关（need）：主开关关着时，本行置灰不可点，并给出提示 */
      var locked = !!(it.need && !S.settings[it.need]);
      html += '<div class="rowline"' + rowAttr + '><div class="lb"><div class="t">' + t(it.label) + '</div>';
      if (it.k === 'aval') html += '<div class="s">' + t('s_alert_note') + '</div>';
      /* 说明文字：置灰时给「先开主开关」提示；否则按开关状态切「说明 / 已关闭」 */
      var descKey = it.desc;
      if (locked && it.needHint) descKey = it.needHint;
      else if (it.descOff && !S.settings[it.k]) descKey = it.descOff;
      if (descKey) html += '<div class="s">' + t(descKey) + '</div>';
      html += '</div>';
      if (it.type === 'sw') {
        html += '<div class="sw' + (S.settings[it.k] ? ' on' : '') + (locked ? ' locked' : '') + '"' +
                (locked ? '' : ' data-act="sw" data-k="' + it.k + '"') + '><i></i></div>';
      } else if (it.type === 'note') {
        /* 纯说明块：没有控件 */
      } else if (it.type === 'link') {
        html += '<div class="vl">' + ic('chevR', 'chev') + '</div>';
      } else if (it.type === 'sel') {
        var opts = t(it.opts), v = S.settings[it.k];
        var idx = (it.k === 'lang') ? (S.settings.lang === 'en' ? 2 : 0) : ['high','std','km','m','pace','thin','GCJ-02','gpx','skip'].indexOf(v);
        if (it.k === 'locmode') idx = v === 'high' ? 0 : 1;
        if (it.k === 'udist') idx = v === 'km' ? 0 : 1;
        if (it.k === 'ualt') idx = v === 'm' ? 0 : 1;
        if (it.k === 'pace') idx = v === 'pace' ? 0 : 1;
        if (it.k === 'maptype') idx = v === 'std' ? 0 : 1;
        if (it.k === 'lw') idx = ['thin','mid','thick'].indexOf(v);
        if (it.k === 'crs') idx = v === 'GCJ-02' ? 0 : 1;
        if (it.k === 'gpx') idx = v === 'gpx' ? 0 : 1;
        if (it.k === 'conflict') idx = ['skip','overwrite','copy','ask'].indexOf(v);
        if (idx < 0) idx = 0;
        html += '<div class="vl" data-act="nop" style="cursor:pointer">' + opts[idx] + ' ' +
          ic('chevR', 'chev') + '</div>';
      } else if (it.type === 'num') {
        html += '<div class="vl" data-act="nop" style="cursor:pointer"><span class="tag n">' +
          S.settings[it.k] + ' ' + t(it.unit) + '</span></div>';
      } else if (it.type === 'btn') {
        html += '<button class="btn gray sm" data-go="' + it.go + '">' + t(it.label) + '</button>';
      } else if (it.type === 'act') {
        html += '<div class="vl" data-act="' + it.act + '" style="cursor:pointer">' + t(it.label) + '</div>';
      }
      html += '</div>';
    });
    html += '</div>';
  });
  return '<div class="page">' + appbar(t('p14_t'), '', 'p21') + '<div style="padding-bottom:8px">' + html + '</div>' +
    '<div class="card" style="margin:0 12px 14px"><div class="rowline">' +
      '<div class="lb"><div class="t">' + t('s_lang') + '</div></div>' +
      '<div class="chips">' +
        ['zh','en'].map(function (g) {
          return '<button class="chip' + (S.lang === g ? ' on' : '') + '" data-act="lang" data-v="' + g + '">' +
            (g === 'zh' ? '简体中文' : 'English') + '</button>';
        }).join('') + '</div></div></div>' + '</div>';
};

/* P-21 个人信息（「我的」Tab 的落地页；设置页 P-14 由页内按钮进入） */
pages.p21 = function () {
  var tot = S.trips.reduce(function (a, x) {
    a.d += x.dist; a.t += x.dur; a.a += x.asc; return a; }, {d:0,t:0,a:0});
  var nick = S.profile.nick || t('p21_nick_default');
  return '<div class="page">' + appbar(t('p21_t')) +
    '<div class="card" style="margin:12px"><div class="rowline" data-act="editnick">' +
      '<div style="width:52px;height:52px;border-radius:50%;background:#E8F1FE;color:#1B4F9C;' +
        'display:flex;align-items:center;justify-content:center;flex:none">' + ic('user') + '</div>' +
      '<div class="lb" style="margin-left:12px"><div class="t">' + esc(nick) + '</div>' +
        '<div class="s">' + t('p21_nick_hint') + '</div></div>' +
      '<div class="vl">' + ic('chevR','chev') + '</div>' +
    '</div></div>' +
    '<div class="card" style="margin:0 12px 12px"><div style="display:flex;flex-wrap:wrap">' +
      '<div style="width:50%;text-align:center;padding:12px 0"><div style="font-size:19px;font-weight:600;color:#2F80ED">' +
        S.trips.length + '</div><div style="font-size:11px;color:var(--text-2);margin-top:3px">' + t('p21_st_trips') + '</div></div>' +
      '<div style="width:50%;text-align:center;padding:12px 0"><div style="font-size:19px;font-weight:600;color:#2F80ED">' +
        (tot.d / 1000).toFixed(1) + ' ' + t('km') + '</div><div style="font-size:11px;color:var(--text-2);margin-top:3px">' + t('p21_st_dist') + '</div></div>' +
      '<div style="width:50%;text-align:center;padding:12px 0"><div style="font-size:19px;font-weight:600;color:#2F80ED">' +
        Math.round(tot.a) + ' m</div><div style="font-size:11px;color:var(--text-2);margin-top:3px">' + t('p21_st_asc') + '</div></div>' +
      '<div style="width:50%;text-align:center;padding:12px 0"><div style="font-size:19px;font-weight:600;color:#2F80ED">' +
        Math.round(tot.t / 3600) + 'h</div><div style="font-size:11px;color:var(--text-2);margin-top:3px">' + t('p21_st_time') + '</div></div>' +
    '</div></div>' +
    '<div class="card" style="margin:0 12px 14px"><div class="rowline" data-go="p14">' +
      '<div class="lb"><div class="t">' + t('p21_settings') + '</div></div>' +
      '<div class="vl">' + ic('chevR','chev') + '</div>' +
    '</div></div>' +
    '<div class="card" style="margin:0 12px 14px"><div class="rowline" data-go="p15">' +
      '<div class="lb"><div class="t">' + t('p21_about') + '</div></div>' +
      '<div class="vl">' + ic('chevR','chev') + '</div>' +
    '</div></div>' +
  '</div>';
};

/* P-15 关于 */
pages.p15 = function () {
  return '<div class="page">' + appbar(t('p15_t'), '', 'p14') +
    '<div class="pad" style="text-align:center;padding-top:26px">' +
      '<div style="width:60px;height:60px;margin:0 auto 12px;color:#2F80ED">' + ic('mtn') + '</div>' +
      '<div style="font-size:19px;font-weight:700">' + t('app') + '</div>' +
      '<div style="font-size:12px;color:var(--text-2);margin-top:4px">v1.0.0 (1)</div>' +
      '<div style="font-size:13px;color:var(--text-2);margin-top:14px;line-height:1.7">' + t('p15_desc') + '</div>' +
    '</div>' +
    '<div class="card"><div class="rowline"><div class="lb"><div class="t">' + t('p15_repo') + '</div>' +
      '<div class="s">github.com/hxzhang2000/GoHiking</div></div>' + ic('chevR', 'chev') + '</div>' +
      '<div class="rowline"><div class="lb"><div class="t">' + t('p15_lic') + '</div></div>' +
      '<div class="vl">Apache-2.0</div></div>' +
      '<div class="rowline"><div class="lb"><div class="t">' + t('p15_priv') + '</div></div>' +
      ic('chevR', 'chev') + '</div>' +
      '<div class="rowline"><div class="lb"><div class="t">' + t('p15_issue') + '</div></div>' +
      ic('chevR', 'chev') + '</div></div>' +
    '<div class="hint">' + (L() === 'en'
      ? 'This build uses no real AMap key. Configure yours in local.properties before building.'
      : '本原型不含真实高德 Key。构建前请在 local.properties 中配置你自己的 Key。') + '</div>' +
  '</div>';
};

/* P-16 导出进度 */
pages.p16 = function () {
  var e = S.exp;
  var fname = 'GoHiking_Backup_20260919_165800.zip';
  return '<div class="page">' + appbar(t('p16_t'), '', 'p14') +
    '<div class="pad">' +
      '<div class="card" style="margin:0">' +
        '<div class="rowline"><div class="lb"><div class="t">' + t('p16_file') + '</div>' +
          '<div class="s">' + fname + '</div></div>' +
          '<span class="tag ' + (e.done ? 'g' : 'b') + '">' + (e.done ? t('p16_done') : t('p16_prep')) + '</span></div>' +
        '<div style="padding:4px 14px 16px">' +
          '<div class="prog' + (e.done ? ' ok' : '') + '"><i style="width:' + e.pct + '%"></i></div>' +
          '<div style="font-size:12px;color:var(--text-2);margin-top:8px">' + e.pct + '% · ' +
            (e.done ? '42 ' + t('p17_cnt_t') + ' · 5 ' + t('p17_cnt_r')
              : Math.round(e.pct / 100 * 42) + ' / 42 ' + t('p17_cnt_t')) + '</div>' +
        '</div>' +
      '</div>' +
      (e.done ? '<div class="hint" style="padding-top:14px">' + (L() === 'en'
        ? 'Exported to the folder you picked. The ZIP contains one JSON per trip plus manifest.json.'
        : '已导出到你选择的目录。ZIP 内含逐条记录的 JSON 与 manifest.json。') + '</div>' : '') +
    '</div>' +
    acts(e.done
      ? [{ label:t('done'), go:'p14' },
         { label:t('share'), act:'nop', cls:'pri', icon:'share' }]
      : [{ label:t('cancel'), act:'cancelxp' }]) +
  '</div>';
};

/* P-17 导入预览 */
pages.p17 = function () {
  var pol = S.imp.policy;
  return '<div class="page">' + appbar(t('p17_t'), '', 'p14') +
    '<div class="pad">' +
      '<div class="card" style="margin:0">' +
        '<div class="rowline"><div class="lb"><div class="t">' + t('p17_file') + '</div>' +
          '<div class="s">GoHiking_Backup_20260919_165800.zip · 4.2 MB</div></div>' +
          '<span class="tag b">ZIP</span></div>' +
        '<div class="rowline"><div class="lb"><div class="t">' + t('p17_cnt_t') + '</div></div>' +
          '<div class="vl">42</div></div>' +
        '<div class="rowline"><div class="lb"><div class="t">' + t('p17_cnt_r') + '</div></div>' +
          '<div class="vl">5</div></div>' +
        '<div class="rowline"><div class="lb"><div class="t">' + t('p17_cnt_m') + '</div></div>' +
          '<div class="vl">0</div></div>' +
        '<div class="rowline"><div class="lb"><div class="t">' + t('p17_range') + '</div></div>' +
          '<div class="vl">2026-03-02 — 2026-09-19</div></div>' +
        '<div class="rowline"><div class="lb"><div class="t">' + t('p17_conflict') + '</div></div>' +
          '<div class="vl"><span class="tag o">3 ' + t('p17_conflict') + '</span></div></div>' +
      '</div>' +
      '<div class="card" style="margin-top:12px;background:#FDF6E7">' +
        '<div class="rowline"><span style="color:#B7791F;flex:none">' + ic('warn') + '</span>' +
        '<div class="lb"><div class="s" style="color:#7A5310">' + t('p17_crs_warn') + '</div></div></div>' +
      '</div>' +
      '<div class="sec-title" style="padding-left:2px">' + t('p17_policy') + '</div>' +
      '<div class="chips" style="padding:0 2px">' +
        [['skip','p18_pol'],['overwrite','p18_pol2'],['copy','p18_pol3'],['ask','p18_pol4']].map(function (c) {
          return '<button class="chip' + (pol === c[0] ? ' on' : '') + '" data-act="policy" data-v="' + c[0] + '">' +
            t(c[1]) + '</button>';
        }).join('') + '</div>' +
      '<div class="sec-title" style="padding-left:2px">' + t('p17_conflict') + ' · ' + t('p17_cnt_t') + '</div>' +
      '<div class="card" style="margin:0">' +
        [['梧桐山','Wutongshan','2026-09-19 07:12'],
         ['梧桐山','Wutongshan','2026-09-19 07:12'],
         ['七娘山','Qiniangshan','2026-08-11 06:40']].map(function (c, i) {
          return '<div class="rowline"><div class="lb"><div class="t">' + esc(L() === 'en' ? c[1] : c[0]) +
            '</div><div class="s">' + c[2] + ' · ' +
            (i === 2 ? (L() === 'en' ? 'Same name + start time — possible duplicate' : '名称 + 开始时间相同 — 疑似重复')
                     : (L() === 'en' ? 'Same trip id' : 'trip.id 相同')) + '</div></div>' +
            '<span class="tag ' + (i === 2 ? 'n' : 'o') + '">' +
            (i === 2 ? (L() === 'en' ? 'Suspected' : '疑似') : t('p17_conflict')) + '</span></div>';
        }).join('') + '</div>' +
    '</div>' +
    acts([{ label:t('p17_onlyview'), go:'p14' },
           { label:t('p17_start'), go:'p18', cls:'pri' }]) +
  '</div>';
};

/* P-18 导入结果 */
pages.p18 = function () {
  return '<div class="page">' + appbar(t('p18_t'), '', 'p14') +
    '<div class="pad">' +
      '<div class="card" style="margin:0"><div class="summary">' +
        '<div class="c"><div class="v" style="color:var(--ok)">38</div><div class="k">' + t('p18_ok') + '</div></div>' +
        '<div class="c"><div class="v" style="color:var(--text-2)">3</div><div class="k">' + t('p18_skip') + '</div></div>' +
        '<div class="c"><div class="v" style="color:var(--danger)">1</div><div class="k">' + t('p18_fail') + '</div></div>' +
      '</div></div>' +
      '<div class="sec-title">' + t('p18_reason') + '</div>' +
      '<div class="card" style="margin:0">' +
        '<div class="rowline"><div class="lb"><div class="t">trips/8f21c0a4-....json</div>' +
          '<div class="s">' + (L() === 'en'
            ? 'Checksum mismatch — file skipped (see 7.5)'
            : '校验和不匹配 — 已跳过该文件（见 7.5）') + '</div></div>' +
          '<span class="tag r">' + t('p18_fail') + '</span></div>' +
      '</div>' +
      '<div class="hint" style="padding-top:14px">' + (L() === 'en'
        ? 'Import is transactional: one failed file never affects the others, and re-importing the same archive produces no duplicates.'
        : '导入是事务化的：单条失败不影响其他条；重复导入同一备份不会产生重复数据。') + '</div>' +
    '</div>' +
    acts([{ label:t('done'), go:'p14', cls:'pri' }]) +
  '</div>';
};

/* P-19 盲步行走页
   盲行模式：默认不渲染底图、轨迹与目标点，只给「方向 + 距离」。
   「结束本次」按钮内不再放长按提示行——与并排的「再走一个」保持等高；
   App 侧同样只保留点击路径（长按为快捷方式，不常驻文字说明）。 */
pages.p19 = function () {
  var paused = S.rec.paused;
  var voiceOn = S.settings.voice;
  var remaining = 1240;    // 剩余直线距离（米）
  var walked = 320;        // 已走距离（米）
  var walkedSec = 504;     // 运动时长（秒）
  var speak = '<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.85" ' +
    'stroke-linecap="round" stroke-linejoin="round"><path d="M4 9.5v5h3.6L12.4 19V5L7.6 9.5H4z"/>' +
    (voiceOn ? '<path d="M15.8 9.4a4 4 0 0 1 0 5.2"/><path d="M18.6 6.6a8 8 0 0 1 0 10.8"/>'
             : '<path d="M16.2 9.8 21 14.2M21 9.8l-4.8 4.4"/>') + '</svg>';
  return '<div class="page" style="background:var(--surface-2)">' +
    appbar('',
      '<button class="iconbtn" data-act="pause" title="' + (paused ? t('p08_resume') : t('p08_pause')) + '">' +
        ic(paused ? 'play' : 'pause') + '</button>' +
      '<button class="iconbtn" data-act="sw" data-k="voice" title="' + t('p19_voice') + '"' +
        (voiceOn ? '' : ' style="color:var(--text-3)"') + '>' + speak + '</button>',
      'p02') +
    '<div style="flex:1;display:flex;flex-direction:column;align-items:center;justify-content:center;padding:0 20px">' +
      (paused ? '<div style="margin-bottom:16px;padding:5px 14px;border-radius:999px;background:var(--surface);' +
        'border:1px solid var(--line);font-size:12px;color:var(--text-2)">' + t('p08_paused') + '</div>' : '') +
      /* 方向箭头：相对设备朝向旋转 35°（示意值） */
      '<div style="width:96px;height:96px;border-radius:26px;background:var(--surface);border:1px solid var(--line);' +
        'box-shadow:0 2px 10px rgba(27,31,36,.08);display:flex;align-items:center;justify-content:center">' +
        '<div style="width:0;height:0;border-left:21px solid transparent;border-right:21px solid transparent;' +
        'border-bottom:36px solid var(--primary);transform:rotate(35deg)"></div>' +
      '</div>' +
      '<div style="margin-top:26px;text-align:center">' +
        '<div style="font-size:48px;font-weight:600;line-height:1;letter-spacing:4px;' +
          'font-variant-numeric:tabular-nums">' + remaining + '</div>' +
        '<div style="font-size:14px;color:var(--text-2);margin-top:6px">' + t('m') + '</div>' +
        '<div style="font-size:12px;color:var(--text-3);margin-top:10px">' + t('p19_left') + '</div>' +
      '</div>' +
      '<div style="margin-top:24px;font-size:13px;color:var(--text-2)">' + t('p19_walked') + ' ' +
        walked + ' ' + t('m') + ' · ' + fmtDur(walkedSec) + '</div>' +
      '<div style="margin-top:8px;font-size:12px;color:var(--text-3);text-align:center">' +
        t('p19_note') + '</div>' +
    '</div>' +
    '<div class="acts">' +
      '<button class="btn gray" data-go="p20">' + t('p19_end') + '</button>' +
      '<button class="btn pri" data-go="p02">' + t('p19_again') + '</button>' +
    '</div>' +
  '</div>';
};

/* P-20 盲步揭晓面板
   已到达：这里才允许出现底图与目标标记。地点名三级兜底 = POI → 逆地理 → 未知地点。 */
pages.p20 = function () {
  var place = t('p20_place') || t('p20_unknown_place');
  var walked = '1 180';    // 实际走的距离（米）
  var durSec = 1471;       // 用时（秒）
  var ascent = 62;         // 爬升（米）
  return '<div class="page">' +
    '<div style="text-align:center;padding:30px 16px 0">' +
      '<div style="font-size:20px;font-weight:700;color:var(--ok)">✦ ' + t('p20_arrive') + '</div>' +
      '<div style="font-size:24px;font-weight:700;margin-top:16px">' + place + '</div>' +
      '<div style="font-size:13px;color:var(--text-2);margin-top:8px">' + t('p20_lat') + ' 40.0123 · ' +
        t('p20_lng') + ' 116.4056</div>' +
    '</div>' +
    /* 目标位置缩略图 + 目标标记 */
    '<div class="map fixed" style="height:150px;margin:16px 12px 0;border-radius:var(--r-card)">' +
      contours() +
      '<svg class="lines" viewBox="0 0 100 100" preserveAspectRatio="none">' +
        poly(TRACK, '#2F80ED', 5, null) + '</svg>' +
      markerHTML({t:'WP', x:71, y:42, n:1}) +
      '<div style="position:absolute;left:10px;bottom:10px;display:flex;align-items:center;gap:5px;' +
        'font-size:10px;color:#5A616B;background:rgba(255,255,255,.9);padding:4px 8px;border-radius:6px">' +
        '<span style="width:13px;height:13px;display:block;flex:none">' + ic('map') + '</span>' +
        t('p20_thumb') + '</div>' +
    '</div>' +
    '<div style="padding:16px 16px 0;text-align:center">' +
      '<div style="font-size:14px;color:var(--text-2)">' + t('p20_walked') + ' ' + walked + ' ' + t('m') +
        ' · ' + t('p20_elapsed') + ' ' + fmtDur(durSec) + '</div>' +
      '<div style="font-size:14px;color:var(--text-2);margin-top:8px">' + t('p20_ascent') + ' ' + ascent + ' ' +
        t('m') + ' · ' + t('p20_pace') + ' 12\'21"</div>' +
    '</div>' +
    acts([{ label:t('p20_again'), go:'p19' },
          { label:t('p20_save'), act:'savetrip', cls:'pri' }]) +
    '<div style="text-align:center;padding:0 16px 24px">' +
      '<button class="btn ghost sm" data-act="saveroute">' + t('p20_save_plan') + '</button>' +
    '</div>' +
  '</div>';
};

function gradOf(i) {
  var a = ['#7BA05B,#3D5A2A', '#5B84A0,#26404F', '#A08A5B,#4F4026',
           '#8A5B7B,#3F2540', '#5BA08C,#264F45', '#A05B5B,#4F2626'];
  return a[i % a.length];
}
function photoStrip(active) {
  var out = '';
  for (var i = 0; i < 14; i++) {
    out += '<div class="ph' + (i === active ? ' on' : '') + '" data-act="openph" data-i="' + i + '" ' +
      'style="background:linear-gradient(150deg,' + gradOf(i) + ')">' +
      (i % 4 === 3 ? '<span class="vid">0:' + String(12 + i).padStart(2, '0') + '</span>' : '') + '</div>';
  }
  return out;
}

/* 「扫描附近设备」区块（按钮 + 状态 + 结果分区）。
   ⚠ 位置：**已配对设备列表的下方**（所有者拍板）；结果**单独一区**（不混入已配对列表）。
   ⚠ 每行**只有两样东西**：固定型号名 + 信号强度档位 —— 绝不显示广播名 / MAC 尾号。 */
function wearScanBlock() {
  var sc = S.wear.scan;
  var scanning = sc.phase === 'scanning';
  var denied = sc.phase === 'denied';
  var h = '';
  /* 按钮：描边次按钮（与上面的「添加设备」主按钮分主次） */
  h += '<div style="padding:0 12px 12px">' +
    '<button class="btn gray block" data-act="wearscan"' + (scanning || denied ? ' disabled' : '') + '>' +
    (scanning ? '<span class="spin" style="width:16px;height:16px;margin:0;flex:none"></span>' : '') +
    '<span>' + esc(t(scanning ? 'w_scan_running' : 'w_scan_btn')) + '</span></button></div>';
  if (scanning) return h;
  if (denied) {
    /* 权限被拒 ⇒ 按钮置灰 + 说明为什么（降级不阻断：已配对设备照常用） */
    h += '<div class="notice" style="margin:0 12px 12px;align-items:flex-start">' +
      ic('info', 'ic') + '<span class="tx"><b>' + esc(t('w_scan_perm_t')) + '</b><br>' +
      esc(t('w_scan_perm_d')) + '</span></div>';
    return h;
  }
  if (sc.phase === 'empty') {
    h += '<div class="card"><div class="rowline"><div class="lb"><div class="s" style="margin-top:0">' +
      esc(t('w_scan_empty')) + '</div></div></div></div>';
    return h;
  }
  if (sc.phase === 'failed') {
    h += '<div class="card"><div class="rowline"><div class="lb"><div class="s" style="margin-top:0;color:var(--danger-fg)">' +
      esc(tf('w_scan_fail', wearReason('HOST_OCCUPIED').text)) + '</div></div></div></div>';
    return h;
  }
  if (sc.phase === 'found') {
    /* 结果分区：标题「附近设备」+「附近 N 台」 */
    h += '<div class="sec-title" style="display:flex;align-items:center;justify-content:space-between">' +
      '<span>' + esc(t('w_scan_sec')) + '</span>' +
      '<span style="font-weight:400;letter-spacing:0">' + esc(tf('w_scan_count', sc.results.length)) + '</span></div>';
    h += '<div class="card">' + sc.results.map(function (d) {
      var sigText = { strong:'w_scan_sig_strong', medium:'w_scan_sig_medium', weak:'w_scan_sig_weak' }[d.sig];
      return '<div class="wdev" data-act="wearscanpick">' +
        '<div class="w-ico">' + ic('wear') + '</div>' +
        '<div class="main"><div class="nm">' + esc(d.model) + '</div>' +
        '<div class="st">' + ic('bt', 'ic') + '<span>' + esc(t(sigText)) + '</span></div></div>' +
        '</div>';
    }).join('') + '</div>';
  }
  return h;
}

/* 「扫描附近设备」的演示态下拉（原型演示用）。 */
function wearScanDemo() {
  var opts = [
    ['idle', '未扫描 / Idle'],
    ['scanning', '正在扫描 / Scanning'],
    ['found', '扫到 2 台 / Found'],
    ['empty', '没扫到 / Empty'],
    ['failed', '扫描失败 / Failed'],
    ['denied', '权限被拒 / Denied']
  ].map(function (o) {
    return '<option value="' + o[0] + '"' + (o[0] === S.wear.scan.phase ? ' selected' : '') + '>' + o[1] + '</option>';
  }).join('');
  return '<div class="demo"><span class="lb">' + esc(t('w_scan_demo')) + '</span>' +
    '<select id="wearScanSel">' + opts + '</select></div>';
}

/* ============================================================
   P-22 健康设备（§9.2）
   ============================================================ */
pages.p22 = function () {
  var devs = wearDevices();
  var html = appbar(t('w_page'), '', 'p14');
  /* 采集关闭提示条（§9.2） */
  if (!S.settings.wearcollect) {
    html += '<div class="notice">' + ic('info', 'ic') +
      '<span class="tx">' + esc(t('w_collect_off')) + '</span>' +
      '<button class="act" data-act="wearcollecton">' + esc(t('w_collect_on')) + '</button></div>';
  }
  if (!devs.length) {
    /* 空状态：没有设备（不画占位卡，只给引导） */
    html += '<div class="empty">' +
      '<div class="ic">' + ic('wear') + '</div>' +
      '<div class="t">' + esc(t('w_empty_t')) + '</div>' +
      '<div class="d">' + esc(t('w_empty_d')) + '</div>' +
      '<div style="margin-top:22px">' +
      '<button class="btn pri" data-go="p23">' + ic('plus') + esc(t('w_add')) + '</button>' +
      '</div></div>';
    /* ⚠ 扫描入口**始终显示**（哪怕一台设备都没绑）—— 这类戒指根本没法被系统蓝牙配对 */
    html += wearScanBlock() + wearScanDemo();
    return '<div class="page">' + html + '</div>';
  }
  /* 设备列表 */
  html += '<div class="card" style="margin-top:12px">' + devs.map(function (d, i) {
    var s = wearDeviceState(d);
    var capIcons = d.caps.map(function (c) { return ic(wearCapMeta(c).icon); }).join('');
    var batt = d.batt == null ? t('w_none') : d.batt + '%';
    return '<div class="wdev" data-act="opendev" data-i="' + i + '">' +
      '<div class="w-ico">' + ic('wear') + '</div>' +
      '<div class="main">' +
        '<div class="nm">' + esc(d.name) + '</div>' +
        '<div class="st' + (s.state === 'UNAVAILABLE' ? ' bad' : '') + '">' + ic(wearStatusIcon(s.state), 'ic') +
          '<span>' + esc(wearStatusText(s.state, s.reason)) + '</span></div>' +
        '<div class="kv"><span>' + esc(t('w_model')) + ' <b>' + esc(d.model) + '</b></span>' +
          '<span>' + esc(t('w_fw')) + ' <b>' + esc(d.fw) + '</b></span>' +
          '<span>' + esc(t('w_batt')) + ' <b>' + esc(batt) + '</b></span>' +
          (d.battAt ? '<span>' + esc(tf('w_batt_at', d.battAt)) + '</span>' : '') + '</div>' +
        '<div class="kv"><span class="capi">' + capIcons + '</span>' +
          '<span>' + esc(tf('w_cap_count', d.caps.length)) + '</span></div>' +
      '</div>' + ic('chevR', 'chev') + '</div>';
  }).join('') + '</div>';
  /* 底部操作区（只留「添加设备」） */
  html += acts([{ label:t('w_add'), go:'p23', cls:'pri', icon:'plus' }]);
  /* ⚠ 扫描入口在**已配对设备列表的下方**（所有者拍板的位置） */
  html += wearScanBlock() + wearScanDemo();
  return '<div class="page">' + html + '</div>';
};

/* ============================================================
   P-23 添加设备 / 配对流程（§9.3）—— 四个子态：权限 / 扫描 / 配对中 / 失败
   ============================================================ */
pages.p23 = function () {
  var ph = S.wear.pair.phase;
  var html = appbar(t('w_pair_t'), '', 'p22');
  if (ph === 'perm') {
    html += '<div class="pairwrap">' +
      '<div class="ic">' + ic('lock') + '</div>' +
      '<div class="t">' + esc(t('w_pair_perm_t')) + '</div>' +
      '<div class="d">' + esc(t('w_pair_perm_d')) + '</div>' +
      '<div class="d2">' + esc(t('w_pair_perm_loc')) + '</div>' +
      '</div>' +
      acts([{ label:t('w_pair_allow'), act:'pairallow', cls:'pri' }]) +
      '<div style="padding:0 16px 24px;text-align:center">' +
      '<button class="btn ghost sm" data-act="nop">' + esc(t('w_pair_settings')) + '</button></div>';
  } else if (ph === 'scan') {
    html += '<div class="pairwrap">' +
      '<div class="spin"></div>' +
      '<div class="t">' + esc(t('w_pair_scan_t')) + '</div>' +
      '<div class="d">' + esc(t('w_pair_scan_d')) + '</div>' +
      '</div>' +
      '<div class="card"><div class="rowline"><div class="lb"><div class="t">' +
        esc(tf('w_pair_found', 2)) + '</div></div></div>' +
      '<div class="found"><div class="f-ico">' + ic('wear') + '</div>' +
        '<div class="f-main"><div class="f-nm">智能手环 A5</div>' +
        '<div class="f-sg">' + esc(tf('w_pair_signal', -58)) + '</div></div>' +
        '<button class="f-btn" data-act="pairpick" data-n="智能手环 A5">' + esc(t('w_pair_btn')) + '</button></div>' +
      '<div class="found"><div class="f-ico">' + ic('wear') + '</div>' +
        '<div class="f-main"><div class="f-nm">智能戒指</div>' +
        '<div class="f-sg">' + esc(tf('w_pair_signal', -71)) + '</div></div>' +
        '<button class="f-btn" data-act="pairpick" data-n="智能戒指">' + esc(t('w_pair_btn')) + '</button></div>' +
      '</div>' +
      acts([{ label:t('w_pair_stop'), act:'pairstop' }]);
  } else if (ph === 'pairing') {
    html += '<div class="pairwrap">' +
      '<div class="spin"></div>' +
      '<div class="t">' + esc(t('w_pair_pairing')) + '</div>' +
      '<div class="d">' + esc(S.wear.pair.name) + '</div>' +
      '<div class="d2">' + esc(t('w_pair_pairing_d')) + '</div>' +
      '</div>' +
      '<div class="demo"><span class="lb">原型演示</span>' +
      '<button class="btn ghost sm" data-act="pairfail">模拟配对失败</button>' +
      '<button class="btn ghost sm" data-act="pairok">' + esc(t('w_pair_ok')) + '</button></div>';
  } else if (ph === 'failed') {
    html += '<div class="pairwrap">' +
      '<div class="ic">' + ic('warn') + '</div>' +
      '<div class="t">' + esc(t('w_pair_fail_t')) + '</div>' +
      '<div class="d">' + esc(t('w_pair_fail_d')) + '</div>' +
      '</div>' +
      acts([{ label:t('back'), act:'pairback' }, { label:t('w_pair_again'), act:'pairretry', cls:'pri' }]);
  } else { /* 没找到设备 */
    html += '<div class="pairwrap">' +
      '<div class="ic">' + ic('search') + '</div>' +
      '<div class="t">' + esc(t('w_pair_empty_t')) + '</div>' +
      '<div class="d">' + esc(t('w_pair_empty_d')) + '</div>' +
      '</div>' +
      acts([{ label:t('back'), act:'pairback' }, { label:t('w_pair_again'), act:'pairretry', cls:'pri' }]);
  }
  return '<div class="page">' + html + '</div>';
};

/* ============================================================
   P-24 设备详情（§9.4）
   ============================================================ */
pages.p24 = function () {
  var devs = wearDevices();
  var d = devs.filter(function (x) { return x.id === S.wear.cur; })[0] || devs[0];
  if (!d) return '<div class="page">' + appbar(t('w_detail_t'), '', 'p22') + '</div>';
  var s = wearDeviceState(d);
  var html = appbar(t('w_detail_t'), '', 'p22');
  /* 头部卡：设备名 + 状态胶囊 + 状态行（与记录页同一句） */
  html += '<div class="card" style="margin:12px"><div class="whead">' +
    '<div class="w-ico">' + ic('wear') + '</div>' +
    '<div class="wh-main"><div class="nm">' + esc(d.name) + '</div>' +
    '<div class="st' + (s.state === 'UNAVAILABLE' ? ' bad' : '') + '">' + ic(wearStatusIcon(s.state), 'ic') +
    '<span>' + esc(wearStatusText(s.state, s.reason)) + '</span></div></div>' +
    '<span class="tag ' + wearPillCls(s.state) + ' pill">' + esc(wearPillText(s.state)) + '</span>' +
    '</div>' +
    (s.state === 'UNAVAILABLE'
      ? '<div class="fx" style="padding:0 14px 13px">' + esc(wearReason(s.reason).fix) + '</div>' : '') +
    '</div>';
  /* 设备信息 */
  html += '<div class="sec-title">' + esc(t('w_info_sec')) + '</div><div class="card">' +
    '<div class="rowline"><div class="lb"><div class="t">' + esc(t('w_model')) + '</div></div>' +
      '<div class="vl">' + esc(d.model) + '</div></div>' +
    '<div class="rowline"><div class="lb"><div class="t">' + esc(t('w_fw')) + '</div></div>' +
      '<div class="vl">' + esc(d.fw) + '</div></div>' +
    '<div class="rowline"><div class="lb"><div class="t">' + esc(t('w_conn')) + '</div></div>' +
      '<div class="vl">' + esc(wearPillText(s.state)) + '</div></div>' +
    '<div class="rowline"><div class="lb"><div class="t">' + esc(t('w_ident')) + '</div>' +
      '<div class="s">' + esc(t('w_ident_d')) + '</div></div></div>' +
    '</div>';
  /* 可用指标（只列已映射的健康能力 + 「已支持 N 项」） */
  html += '<div class="sechead"><span>' + esc(t('w_cap_sec')) + '</span>' +
    '<span class="cnt">' + esc(tf('w_cap_count', d.caps.length)) + '</span></div>';
  if (!d.caps.length) {
    html += '<div class="card"><div class="capempty">' +
      '<div class="ic">' + ic('info') + '</div>' +
      '<div class="t">' + esc(t('w_cap_none_t')) + '</div>' +
      '<div class="d">' + esc(t('w_cap_none_d')) + '</div></div></div>';
  } else {
    html += '<div class="card">' + d.caps.map(function (c) {
      var meta = wearCapMeta(c);
      var v = wearMetricValue(c, s.state, d);
      var val = v == null ? t('w_none') : v + (meta.unit ? ' ' + t(meta.unit) : '');
      var del = t(meta.delivery);
      if (c === 'BATTERY' && d.battAt) del += ' · ' + tf('w_batt_at', d.battAt);
      return '<div class="caprow">' + ic(meta.icon, 'c-ico') +
        '<span class="c-nm">' + esc(t(c === 'HEART_RATE' ? 'w_hr' : (c === 'SPO2' ? 'w_spo2' : 'w_batt'))) + '</span>' +
        '<span class="c-v' + (v == null ? ' none' : '') + '">' + esc(val) + '</span>' +
        '<span class="c-d">' + esc(del) + '</span></div>';
    }).join('') +
    '<div class="caphint">' + esc(t('w_cap_unlisted')) + '</div></div>';
  }
  /* 破坏性操作：解绑（需二次确认） */
  html += acts([{ label:t('w_unbind'), act:'unbind', cls:'red' }]);
  return '<div class="page">' + html + '</div>';
};

/* ============================================================
   记录详情页 · 健康数据（§9.1 之外的第二处出口）
   —— 指标一律由**同一份序列**算出（平均/最高/最低互相自洽），不出现估算值；
   —— 采样：约每分钟 1 点，迷你曲线可读性上限 120 点；
   —— 没有健康数据 ⇒ **整块不画**（不留占位、不留空块）。
   ============================================================ */
function healthSeries(n, kind) {
  var out = [];
  for (var i = 0; i < n; i++) {
    var f = n > 1 ? i / (n - 1) : 0;
    if (kind === 'hr') {
      /* 随爬升上升、途中回落，叠加一点抖动 */
      out.push(Math.round(72 + 50 * Math.sin(Math.PI * Math.pow(f, 0.88)) +
        5 * Math.sin(f * 9.3) + 3 * Math.sin(f * 23)));
    } else {
      /* 血氧：随海拔略降，末端回升 */
      out.push(Math.round(98 - 6 * Math.sin(Math.PI * Math.pow(f, 0.9)) + 1.5 * Math.sin(f * 7.7)));
    }
  }
  return out;
}
function healthStat(series) {
  var sum = 0, max = series[0], min = series[0];
  series.forEach(function (v) { sum += v; if (v > max) max = v; if (v < min) min = v; });
  return { avg: Math.round(sum / series.length), max: max, min: min };
}
/* 健康数据区块 + 原型演示条（演示条在区块之外 ⇒ 没有数据时也能切回来） */
function healthBlock(trip) {
  var mode = S.healthDemo;
  var demo = '<div class="demo"><span class="lb">' + esc(t('p11_health_demo')) + '</span>' +
    '<select id="wearHealthSel">' +
    '<option value="full"' + (mode === 'full' ? ' selected' : '') + '>有完整数据 / Full</option>' +
    '<option value="hr"' + (mode === 'hr' ? ' selected' : '') + '>只有心率 / Heart rate only</option>' +
    '<option value="none"' + (mode === 'none' ? ' selected' : '') + '>无数据 / No data</option>' +
    '</select></div>';
  if (mode === 'none') return demo;          /* 无数据 ⇒ 整块不画 */
  var n = Math.max(20, Math.min(120, Math.round(trip.dur / 60)));
  var hr = healthSeries(n, 'hr');
  var hs = healthStat(hr);
  var hasSpo2 = mode === 'full';
  var spo2 = hasSpo2 ? healthSeries(n, 'spo2') : null;
  var ss = spo2 ? healthStat(spo2) : null;
  var none = t('w_none');
  var row = function (label, val) {
    return '<div class="rowline"><div class="lb"><div class="t">' + esc(label) + '</div></div>' +
      '<div class="vl">' + esc(val) + '</div></div>';
  };
  var rows = row(t('p11_hr_avg'), hs.avg + ' ' + t('w_bpm')) +
    row(t('p11_hr_max'), hs.max + ' ' + t('w_bpm')) +
    row(t('p11_hr_min'), hs.min + ' ' + t('w_bpm')) +
    row(t('p11_spo2_avg'), ss ? ss.avg + ' ' + t('w_pct') : none) +
    row(t('p11_spo2_min'), ss ? ss.min + ' ' + t('w_pct') : none) +
    row(t('p11_health_src'), S.wear.devices.length ? S.wear.devices[0].name : '—');
  /* 迷你心率曲线：沿用 P-11 图表 Tab 的画法（同一条渐变 + 折线 + 峰值点） */
  var W = 340, H = 70;
  var lo = hs.min - 4, hi = hs.max + 4, span = hi - lo || 1;
  var pk = Math.max.apply(null, hr), pi = hr.indexOf(pk);
  var d = hr.map(function (v, i) {
    return (i ? 'L' : 'M') + (i / (n - 1) * W).toFixed(1) + ' ' + (H - (v - lo) / span * H).toFixed(1);
  }).join(' ');
  var chart =
    '<div class="chartbox sep"><svg viewBox="0 0 ' + W + ' ' + (H + 18) + '">' +
    '<defs><linearGradient id="hgr" x1="0" y1="0" x2="0" y2="1">' +
    '<stop offset="0" stop-color="#2F80ED" stop-opacity=".26"/>' +
    '<stop offset="1" stop-color="#2F80ED" stop-opacity="0"/></linearGradient></defs>' +
    '<path d="' + d + ' L ' + W + ' ' + H + ' L 0 ' + H + ' Z" fill="url(#hgr)"/>' +
    '<path d="' + d + '" fill="none" stroke="#2F80ED" stroke-width="2.2" stroke-linejoin="round"/>' +
    '<circle cx="' + (W * pi / (n - 1)).toFixed(1) + '" cy="' + (H - (pk - lo) / span * H).toFixed(1) +
    '" r="3.6" fill="#fff" stroke="#E24B4A" stroke-width="2.4"/>' +
    '<text x="4" y="' + (H + 14) + '" font-size="10" fill="#9CA3AF">0</text>' +
    '<text x="' + (W - 52) + '" y="' + (H + 14) + '" font-size="10" fill="#9CA3AF">' +
    Math.round(trip.dur / 60) + ' ' + t('p11_health_min') + '</text>' +
    '<text x="4" y="12" font-size="10" fill="#9CA3AF">' + pk + '</text>' +
    '</svg></div>' +
    '<div class="chartlg"><span><i style="background:#2F80ED"></i>' + t('w_hr') + '</span>' +
    '<span><i style="background:#E24B4A"></i>' +
    esc(tf('p11_health_peak', pk, Math.round(pi / (n - 1) * trip.dur / 60))) + '</span></div>';
  return '<div class="sec-title">' + esc(t('p11_health')) + '</div>' +
    '<div class="card">' + rows + chart + '</div>' + demo;
}

/* ---------------- 渲染 ---------------- */
var view = document.getElementById('view');
var overlay = document.getElementById('overlay');

function render() {
  var fn = pages[S.page] || pages.p02;
  var html = fn();
  if (S.page === 'p13') { view.innerHTML = ''; overlay.innerHTML = html; }
  else { overlay.innerHTML = ''; view.innerHTML = html; }
  var tb = document.getElementById('tabbar');
  if (['p02','p07','p10','p14'].indexOf(S.page) >= 0) {
    tb.style.display = 'flex'; tb.innerHTML = tabbar();
  } else { tb.style.display = 'none'; tb.innerHTML = ''; }
  renderSheet();
  document.documentElement.lang = S.lang === 'en' ? 'en' : 'zh-CN';
  syncSide();
  var q = document.getElementById('q');
  if (q && S.plan.q && document.activeElement !== q) { q.focus(); }
}
function renderSheet() {
  var sh = document.getElementById('sheet');
  if (S.sheetCluster == null) { sh.innerHTML = ''; return; }
  var c = CLUSTERS[S.sheetCluster];
  sh.innerHTML =
    '<div class="mask" data-act="closesheet"></div>' +
    '<div class="sheet"><div class="grab"></div>' +
      '<div class="sh"><span>' + c.n + ' ' + t('p12_sheet') + '</span>' +
        '<button class="iconbtn" data-act="closesheet">' + ic('close') + '</button></div>' +
      '<div class="sc"><div class="photostrip">' + photoStrip(S.selPhoto) + '</div>' +
      '<div class="hint">' + (L() === 'en'
        ? 'Swipe to browse; the map follows the selected photo.'
        : '左右滑动浏览，上方地图自动定位到对应点。') + '</div>' +
      '<div style="height:14px"></div></div>' +
    '</div>';
}
function syncSide() {
  var els = document.querySelectorAll('.side .pbtn');
  for (var i = 0; i < els.length; i++) {
    els[i].classList.toggle('on', els[i].getAttribute('data-go') === S.page);
  }
}

/* ---------------- 记录模拟 ---------------- */
var timer = null;
function startTimer() {
  stopTimer();
  timer = setInterval(function () {
    var r = S.rec;
    if (!r.active || r.paused) return;
    r.sec += 1;
    r.dist += 1.4;
    r.steps += 2;
    var prevAlt = r.alt;
    var progAlt = Math.min(1, r.sec / 2400);   // 前 60% 上坡、后 40% 下撤，覆盖 ALERT_DESCENT
    r.alt = progAlt < 0.6
      ? 120 + (940 - 120) * (progAlt / 0.6)
      : 940 - (940 - 140) * ((progAlt - 0.6) / 0.4);
    r.alt += Math.sin(r.sec / 7) * 3;
    var dAlt = r.alt - prevAlt;
    if (dAlt >= 0) { r.asc += dAlt; } else { r.desc += -dAlt; }
    if (S.settings.alert) {
      if (S.settings.dalert && Math.floor(r.dist / S.settings.dval) > r.lastD) {
        r.lastD = Math.floor(r.dist / S.settings.dval);
        addMarker('ALERT_DISTANCE', (r.lastD * S.settings.dval) >= 1000
          ? (r.lastD * S.settings.dval / 1000).toFixed(0) + 'km'
          : (r.lastD * S.settings.dval) + 'm');
        toast((S.settings.voice ? '[TTS] ' : '') + (L() === 'en'
          ? 'Distance ' + (r.lastD * S.settings.dval) + ' m' : '已行进 ' + (r.lastD * S.settings.dval) + ' 米'));
      }
      if (S.settings.aalert && Math.floor(r.asc / S.settings.aval) > r.lastA) {
        r.lastA = Math.floor(r.asc / S.settings.aval);
        addMarker('ALERT_ASCENT', '+' + (r.lastA * S.settings.aval) + 'm');
        toast((S.settings.voice ? '[TTS] ' : '') + (L() === 'en'
          ? 'Climbed ' + (r.lastA * S.settings.aval) + ' m, altitude ' + Math.round(r.alt) + ' m'
          : '已爬升 ' + (r.lastA * S.settings.aval) + ' 米，当前海拔 ' + Math.round(r.alt) + ' 米'));
      }
      if (S.settings.aalert && Math.floor(r.desc / S.settings.aval) > r.lastDE) {
        r.lastDE = Math.floor(r.desc / S.settings.aval);
        addMarker('ALERT_DESCENT', '-' + (r.lastDE * S.settings.aval) + 'm');
        toast((S.settings.voice ? '[TTS] ' : '') + (L() === 'en'
          ? 'Descended ' + (r.lastDE * S.settings.aval) + ' m, altitude ' + Math.round(r.alt) + ' m'
          : '已下降 ' + (r.lastDE * S.settings.aval) + ' 米，当前海拔 ' + Math.round(r.alt) + ' 米'));
      }
    }
    if (S.page === 'p08') {
      var set = function (id, v) { var e = document.getElementById(id); if (e) e.innerHTML = v; };
      set('rDist', (r.dist / 1000).toFixed(2));
      set('rTime', fmtDur(r.sec));
      set('rAlt', fmtAltN(r.alt) + '<span style="font-size:11px;color:var(--text-2)"> ' + altUnit() + '</span>');
      set('rAsc', '+' + fmtAltN(r.asc));
      set('rSteps', r.steps);
      var m = document.querySelector('.map .lines');
      if (m) {
        var prog = Math.min(1, r.sec / 2400);
        var cut = Math.max(2, Math.round(TRACK.length * (0.15 + prog * 0.85)));
        m.innerHTML = poly(TRACK.slice(0, 11), '#2F80ED', 6, null) + poly(TRACK.slice(0, cut), '#E24B4A', 7, null);
      }
    }
  }, 1000);
}
function stopTimer() { if (timer) { clearInterval(timer); timer = null; } }
function addMarker(type, label) {
  var r = S.rec;
  var prog = Math.min(1, r.sec / 2400);
  var cut = Math.max(2, Math.round(TRACK.length * (0.15 + prog * 0.85)));
  var p = TRACK[Math.min(TRACK.length - 1, cut - 1)];
  var n = r.markers.filter(function (m) { return m.t === type; }).length + 1;
  r.markers.push({ t:type, x:p[0], y:p[1], n:n, label:label, alt:r.alt });
  if (S.page === 'p08') render();
}

/* ---------------- 事件 ---------------- */
function go(p) {
  if (p === 'p08' && !S.rec.active) { /* 直接进入时保持状态 */ }
  S.page = p;
  /* 每次进入配对流程都从「权限检查」开始（§9.3：先进页面先查权限） */
  if (p === 'p23') S.wear.pair.phase = 'perm';
  if (p !== 'p12') S.sheetCluster = null;
  if (p === 'p13') { /* fullscreen */ }
  window.scrollTo(0, 0);
  render();
  if (p === 'p16' && !S.exp.done && !S.exp.running) runExport();
}

document.addEventListener('click', function (ev) {
  var el = ev.target.closest('[data-go],[data-act]');
  if (!el) return;
  var go2 = el.getAttribute('data-go');
  if (go2) { go(go2); return; }
  var act = el.getAttribute('data-act');
  handle(act, el, ev);
});

function handle(act, el, ev) {
  var v = el.getAttribute('data-v');
  var k = el.getAttribute('data-k');
  var i = el.getAttribute('data-i');

  switch (act) {
    case 'nop':
      toast(L() === 'en' ? 'Demo: not wired in this prototype' : '演示：原型中未接线');
      break;

    /* 权限 */
    case 'perm':
      S.perms[k] = true; render(); break;
    case 'permall':
      S.perms = { loc:true, notif:true, sensor:true, media:true }; go('p02'); break;

    /* 选点 */
    case 'pickmode':
      S.plan.picking = v; render(); break;
    case 'useloc':
      S.plan[S.plan.picking] = { n: L() === 'en' ? 'My location' : '我的位置', x:6, y:90 };
      toast(L() === 'en' ? 'Set to current location' : '已设为当前位置'); render(); break;
    case 'swap':
      var a = S.plan.start, b = S.plan.end; S.plan.start = b; S.plan.end = a; render(); break;
    case 'poi':
      var nx = parseFloat(el.getAttribute('data-x')), ny = parseFloat(el.getAttribute('data-y'));
      var nn = el.getAttribute('data-n');
      S.plan[S.plan.picking] = { n:nn, x:nx, y:ny };
      toast((L() === 'en' ? 'Picked map label: ' : '已点选地图标记：') + nn);
      if (S.plan.picking === 'start') S.plan.picking = 'end';
      render(); break;
    case 'pickpoi':
      var sx = parseFloat(el.getAttribute('data-x')), sy = parseFloat(el.getAttribute('data-y'));
      S.plan[S.plan.picking] = { n:el.getAttribute('data-n'), x:sx, y:sy };
      S.plan.q = '';
      if (S.plan.picking === 'start') S.plan.picking = 'end';
      render(); break;
    case 'torec':
      if (!S.plan.start || !S.plan.end) { toast(t('p03_need')); return; }
      go('p04'); break;
    case 'tomanual':
      S.plan.wps = []; go('p05'); break;
    case 'selcand':
      S.plan.sel = parseInt(i, 10); render(); break;

    /* 手动打点 */
    case 'addwp': {
      var box = el.getBoundingClientRect();
      var x = (ev.clientX - box.left) / box.width * 100;
      var y = (ev.clientY - box.top) / box.height * 100;
      if (S.plan.wps.length >= 50) { toast(t('p05_limit')); return; }
      S.plan.wps.push({ x:x, y:y }); render(); break;
    }
    case 'undowp': S.plan.wps.pop(); render(); break;
    case 'snap': S.plan.snap = v; render(); break;
    case 'finishwp':
      if (S.plan.wps.length < 2) { toast(t('p05_need')); return; }
      S.plan.start = { n:'WP1', x:S.plan.wps[0].x, y:S.plan.wps[0].y };
      S.plan.end = { n:'WP' + S.plan.wps.length,
        x:S.plan.wps[S.plan.wps.length - 1].x, y:S.plan.wps[S.plan.wps.length - 1].y };
      go('p06'); break;

    /* 保存计划 */
    case 'saveroute': {
      var ni = document.getElementById('pname'), no = document.getElementById('pnote');
      var nmv = (ni && ni.value) || '梧桐山';
      S.routes.unshift({ id:'pr-' + Date.now(), name:nmv, nameEn:nmv,
        dist:8456, asc:650, desc:630, min:146, diff:'MODERATE',
        created:'2026-09-19', legs:true, note: no ? no.value : '' });
      S.plan = { start:null, end:null, picking:'start', q:'', mode:'auto', sel:0, wps:[],
                 snap:'straight', name:'', note:'' };
      toast(L() === 'en' ? 'Planned route saved' : '计划线路已保存');
      go('p07'); break;
    }
    case 'openroute':
      toast(L() === 'en' ? 'Demo: shown as blue line on the map' : '演示：已在地图上以蓝线显示');
      go('p02'); break;

    /* 记录 */
    case 'startrec':
      S.rec = { active:true, paused:false, sec:0, dist:0, asc:0, desc:0, steps:0, alt:120,
                markers:[], name:'梧桐山', note:'', lastD:0, lastA:0, lastDE:0 };
      startTimer(); go('p08'); break;
    case 'pause':
      S.rec.paused = !S.rec.paused; render(); break;
    case 'mark':
      addMarker('MANUAL', L() === 'en' ? 'Water' : '补水点');
      toast(L() === 'en' ? 'Manual marker added' : '已添加手动标记'); break;
    case 'summit':
      addMarker('SUMMIT', fmtAltN(S.rec.alt) + altUnit());
      toast(L() === 'en' ? 'Summit marked' : '已标记登顶点'); break;
    case 'togglealert':
      S.settings.alert = !S.settings.alert; render(); break;
    case 'backrec':
      toast(L() === 'en' ? 'Recording continues in the background' : '记录仍在后台继续');
      go('p02'); break;
    case 'stoprec':
      stopTimer(); S.rec.active = false; go('p09'); break;
    case 'savetrip': {
      var r = S.rec;
      var ni2 = document.querySelector('[data-act="rname"]');
      var no2 = document.querySelector('[data-act="rnote"]');
      S.trips.unshift({
        id:'t' + Date.now(), name:(ni2 && ni2.value) || r.name,
        nameEn:(ni2 && ni2.value) || 'Hike',
        date:'2026-09-19 ' + new Date().toTimeString().slice(0, 5),
        dur:r.sec, moving:r.sec, paused:0, dist:r.dist, asc:r.asc, desc:r.desc,
        max:r.alt, min:120, steps:r.steps, kcal:Math.round(r.steps * 0.04),
        altSrc:'GPS_ONLY', stepSrc:'SENSOR_COUNTER',
        out:{d:r.dist * 0.52, a:r.asc, de:0, t:r.sec * 0.52},
        ret:{d:r.dist * 0.48, a:0, de:r.desc, t:r.sec * 0.48},
        markers:r.markers.map(function (m) {
          return { t:m.t, n:m.n, ts:fmtDur(r.sec).slice(0, 5),
                   alt:m.alt, extra:m.label || '', note:m.t === 'MANUAL' ? (L() === 'en' ? 'Water' : '补水点') : '' };
        })
      });
      S.rec.active = false; stopTimer();
      toast(L() === 'en' ? 'Trip saved' : '记录已保存');
      go('p10'); break;
    }
    case 'discard':
      overlay.insertAdjacentHTML('beforeend', dialog(t('p09_discard'), '<div>' + t('p09_discard_q') + '</div>',
        [{ label:t('cancel'), act:'closedlg' },
         { label:t('p09_discard'), act:'dodiscard', cls:'dgr' }]));
      break;
    case 'dodiscard':
      S.rec = { active:false, paused:false, sec:0, dist:0, asc:0, desc:0, steps:0, alt:120,
                markers:[], name:'梧桐山', note:'', lastD:0, lastA:0, lastDE:0 };
      stopTimer(); closeDlg(); go('p02'); break;
    case 'closedlg': closeDlg(); break;

    /* 个人信息（P-21）：修改昵称 */
    case 'editnick': {
      var cur = (S.profile.nick || '').slice(0, NICK_MAX);
      var body = '<div class="niwrap"><input class="nickin" data-act="nick" maxlength="' + NICK_MAX +
        '" value="' + esc(cur) + '" placeholder="' + esc(t('p21_nick_label')) + '">' +
        '<div class="cnt" id="nickcnt">' + cur.length + ' / ' + NICK_MAX + '</div></div>';
      overlay.insertAdjacentHTML('beforeend', dialog(t('p21_edit'), body,
        [{ label:t('cancel'), act:'closedlg' },
         { label: t('save'), act:'savenick', cls:'pri' }]));
      var ni = document.querySelector('.nickin');
      if (ni) { ni.focus(); ni.setSelectionRange(ni.value.length, ni.value.length); }
      break;
    }
    case 'savenick': {
      var el = document.querySelector('.nickin');
      S.profile.nick = ((el && el.value) || '').trim().slice(0, NICK_MAX);
      closeDlg(); render();
      toast(L() === 'en' ? 'Nickname saved' : '昵称已保存');
      break;
    }

    /* 记录详情 */
    case 'opentrip':
      S.cur = S.trips[parseInt(i, 10)]; S.tab11 = 'ov'; go('p11'); break;
    case 'tab11': S.tab11 = v; render(); break;

    /* 照片 */
    case 'opencluster': S.sheetCluster = parseInt(i, 10); renderSheet(); break;
    case 'closesheet': S.sheetCluster = null; renderSheet(); break;
    case 'openph': S.selPhoto = parseInt(i, 10); go('p13'); break;
    case 'prevph': S.selPhoto = (S.selPhoto + 13) % 14; render(); break;
    case 'nextph': S.selPhoto = (S.selPhoto + 1) % 14; render(); break;

    /* 设置 */
    case 'sw': S.settings[k] = !S.settings[k]; render(); break;
    case 'lang':
      S.settings.lang = v; S.lang = v; render();
      toast(v === 'en' ? 'Language switched to English' : '已切换为简体中文'); break;
    case 'policy': S.imp.policy = v; render(); break;
    /* F-SET-03 恢复默认（末组「其他」，只留这一项） */
    case 'resetdefault':
      overlay.insertAdjacentHTML('beforeend', dialog(t('s_reset'), '<div>' + t('s_reset_q') + '</div>',
        [{ label:t('cancel'), act:'closedlg' },
         { label:t('s_reset'), act:'doreset', cls:'dgr' }]));
      break;
    case 'doreset':
      S.settings = { lang:S.settings.lang, alert:true, voice:true, dalert:true, dval:100, aalert:true,
                     aval:100, vibe:true, locmode:'high', autopause:false, screenon:true, bg:true,
                     udist:'km', ualt:'m', pace:'pace', maptype:'std', lw:'mid', photocl:true,
                     crs:'GCJ-02', gpx:'none', media:false, cksum:true, conflict:'skip',
                     wearcollect:true, wearSave:true };
      closeDlg(); render();
      toast(L() === 'en' ? 'Settings restored' : '已恢复默认设置'); break;

    /* 健康设备（可穿戴接入层 §9） */
    case 'opendev': {
      var dev = wearDevices()[parseInt(i, 10)];
      if (!dev) break;
      S.wear.cur = dev.id; go('p24'); break;
    }
    case 'wearcollecton':
      S.settings.wearcollect = true; render();
      toast(L() === 'en' ? 'Health data collection is on' : '已开启健康数据采集'); break;
    /* 「扫描附近设备」（第二条发现来源；PRD F-WEAR-66）—— 只由用户点按钮才发起 */
    case 'wearscan':
      if (S.wear.scan.phase === 'denied') break;
      S.wear.scan.phase = 'scanning'; render();
      setTimeout(function () {
        S.wear.scan.phase = 'found'; render();
      }, 1200);
      break;
    /* 点了扫到的那一台 ⇒ 走既有的连接入口 */
    case 'wearscanpick':
      S.wear.cur = 'd3';
      toast(L() === 'en' ? 'Connecting…' : '正在连接…');
      setTimeout(function () { go('p24'); }, 700);
      break;
    /* 配对流程（§9.3） */
    case 'pairallow': S.wear.pair.phase = 'scan'; render(); break;
    case 'pairstop': S.wear.pair.phase = 'empty'; render(); break;
    case 'pairpick':
      S.wear.pair.name = el.getAttribute('data-n') || '智能手环 A5';
      S.wear.pair.phase = 'pairing'; render(); break;
    case 'pairfail': S.wear.pair.phase = 'failed'; render(); break;
    /* 配对成功：Toast + 自动回健康设备页（§9.3） */
    case 'pairok':
      S.wear.pair.phase = 'perm';
      toast(t('w_pair_ok'));
      go('p22'); break;
    case 'pairretry': S.wear.pair.phase = 'scan'; render(); break;
    case 'pairback': S.wear.pair.phase = 'scan'; go('p22'); break;
    /* 解绑（破坏性操作：二次确认） */
    case 'unbind':
      overlay.insertAdjacentHTML('beforeend', dialog(t('w_unbind_t'), '<div>' + esc(t('w_unbind_d')) + '</div>',
        [{ label:t('cancel'), act:'closedlg' },
         { label:t('w_unbind'), act:'dounbind', cls:'dgr' }]));
      break;
    case 'dounbind': {
      var did = S.wear.cur;
      S.wear.devices = S.wear.devices.filter(function (x) { return x.id !== did; });
      closeDlg();
      toast(t('w_unbind_done'));
      go('p22'); break;
    }
    /* 导出 */
    case 'cancelxp':
      overlay.insertAdjacentHTML('beforeend', dialog(t('p16_t'), '<div>' + t('p16_cancel_q') + '</div>',
        [{ label:t('cancel'), act:'closedlg' }, { label:L() === 'en' ? 'Cancel export' : '取消导出',
          act:'docalcelxp', cls:'dgr' }]));
      break;
    case 'docalcelxp':
      S.exp = { running:false, pct:0, done:false }; closeDlg(); go('p14'); break;

    /* 演示控制台 */
    case 'emptytrips':
      S.trips = []; S.cur = null;
      toast(L() === 'en' ? 'Trips cleared — empty state' : '已清空记录，展示空状态'); go('p10'); break;
    case 'emptyroutes':
      S.routes = []; toast(L() === 'en' ? 'Routes cleared — empty state' : '已清空计划，展示空状态');
      go('p07'); break;
    case 'resetdemo':
      S.trips = [SAMPLE]; S.cur = null;
      S.routes = [{ id:'pr-001', name:'梧桐山 泰山涧→好汉坡', nameEn:'Wutongshan, Taishanjian → HaoHanPo',
        dist:8456, asc:650, desc:630, min:146, diff:'MODERATE', created:'2026-09-18', legs:true }];
      S.rec = { active:false, paused:false, sec:0, dist:0, asc:0, desc:0, steps:0, alt:120,
                markers:[], name:'梧桐山', note:'', lastD:0, lastA:0, lastDE:0 };
      S.perms = { loc:false, notif:false, sensor:false, media:false };
      S.settings.wearcollect = true;
      S.wear.rec = { state:'READY', reason:null, advisory:null, hidden:null };
      S.wear.pair = { phase:'perm', name:'智能手环 A5' };
      stopTimer();
      toast(L() === 'en' ? 'Demo data restored' : '演示数据已重置'); go('p01'); break;
  }
}
function closeDlg() {
  var d = overlay.querySelector('.dlg'); if (d) d.remove();
}

/* 导出动画 */
var expTimer = null;
function runExport() {
  S.exp = { running:true, pct:0, done:false };
  clearInterval(expTimer);
  expTimer = setInterval(function () {
    S.exp.pct += Math.random() * 13 + 5;
    if (S.exp.pct >= 100) {
      S.exp.pct = 100; S.exp.done = true; S.exp.running = false;
      clearInterval(expTimer);
    }
    if (S.page === 'p16') render();
  }, 260);
}

document.addEventListener('input', function (ev) {
  var el = ev.target;
  var act = el.getAttribute && el.getAttribute('data-act');
  if (act === 'q') { S.plan.q = el.value; render();
    var q = document.getElementById('q');
    if (q) { q.focus(); q.setSelectionRange(q.value.length, q.value.length); } }
  if (act === 'nick') {
    // 限长（F-PROF-01）：输入层就挡住，避免「存进去被静默截断」
    if (el.value.length > NICK_MAX) el.value = el.value.slice(0, NICK_MAX);
    var c = document.getElementById('nickcnt');
    if (c) c.textContent = el.value.length + ' / ' + NICK_MAX;
  }
});
/* 直接跳页时重置导出状态 */
var _go = go;
go = function (p) { if (p !== 'p16') { clearInterval(expTimer); } _go(p); };

/* select 的变更单独走 change 事件（点击事件由 [data-act] 分发，不能沾 select，否则下拉会被重绘打断） */
document.addEventListener('change', function (ev) {
  var el = ev.target;
  if (!el || !el.id) return;
  if (el.id === 'wearStateSel') {
    var parts = el.value.split(':');
    var st = parts[0], extra = parts[1] || '';
    var rec = S.wear.rec;
    if (st === 'OFF') {
      rec.hidden = extra;
      rec.state = 'READY'; rec.reason = null; rec.advisory = null;
      /* 「采集开关关闭」同时把全局开关也拨到关 —— 三屏一致 */
      if (extra === 'collect') S.settings.wearcollect = false;
    } else {
      rec.hidden = null;
      /* 离开「采集开关关闭」演示态 ⇒ 把全局开关拨回来，卡片才画得出来 */
      S.settings.wearcollect = true;
      if (st === 'UNAVAILABLE') { rec.state = 'UNAVAILABLE'; rec.reason = extra; rec.advisory = null; }
      else if (extra === 'lowbattery' || extra === 'notworn') {
        rec.state = 'READY'; rec.reason = null; rec.advisory = extra;
      } else { rec.state = st; rec.reason = null; rec.advisory = null; }
    }
    render();
  }
  if (el.id === 'wearHealthSel') {
    S.healthDemo = el.value;
    render();
  }
  if (el.id === 'wearScanSel') {
    S.wear.scan.phase = el.value;
    render();
  }
});

/* ---------------- 侧栏 ---------------- */
var PAGES = [
  ['p01','P-01','权限引导页'], ['p02','P-02','首页地图'], ['p03','P-03','计划 · 选点页'],
  ['p04','P-04','计划 · 推荐列表'], ['p05','P-05','计划 · 手动打点'], ['p06','P-06','计划 · 保存'],
  ['p07','P-07','计划线路列表'], ['p08','P-08','记录页'], ['p09','P-09','记录保存页'],
  ['p10','P-10','运动记录列表'], ['p11','P-11','运动记录详情'], ['p12','P-12','照片地图'],
  ['p13','P-13','全屏媒体查看器'], ['p14','P-14','设置'], ['p15','P-15','关于'],
  ['p16','P-16','导出进度'], ['p17','P-17','导入预览'], ['p18','P-18','导入结果'],
  ['p19','P-19','盲步行走页'], ['p20','P-20','盲步揭晓面板'], ['p21','P-21','个人信息页'],
  ['p22','P-22','健康设备'], ['p23','P-23','添加设备（配对）'], ['p24','P-24','设备详情']
];
function buildSide() {
  var box = document.getElementById('plist');
  box.innerHTML = PAGES.map(function (p) {
    return '<button class="pbtn" data-go="' + p[0] + '"><code>' + p[1] + '</code>' + p[2] + '</button>';
  }).join('');
}

/* ---------------- 启动 ---------------- */
/* 支持 #p11 这样的深链直达页面（刷新后仍停留在当前页） */
var _hash = (location.hash || '').replace('#', '');
if (pages[_hash]) S.page = _hash;
var _goHash = go;
go = function (p) { try { history.replaceState(null, '', '#' + p); } catch (e) {} _goHash(p); };

function fit() {
  var ph = document.querySelector('.phone');
  var h = window.innerHeight - 40, w = window.innerWidth - 380;
  var s = Math.min(1, h / 874, w / 415);
  if (s <= 0) s = 1;
  ph.style.transform = 'scale(' + s.toFixed(3) + ')';
  var st = document.querySelector('.stage');
  st.style.height = (874 * s) + 'px';
}
window.addEventListener('resize', fit);
buildSide();
fit();
render();

/* 启动时钟 */
setInterval(function () {
  var e = document.getElementById('clock');
  if (e) { var d = new Date();
    e.textContent = d.getHours() + ':' + String(d.getMinutes()).padStart(2, '0'); }
}, 10000);

})();
