"""MSHD 2.0 第1迭代详细设计的参考实现（设计验证用，不是产品代码）。

用途：把详细设计说明书中的判定表、伪代码按原样实现，用第6章的单元测试用例核对
预期结果是否自洽。产品代码按说明书用 Java/Spring Boot 实现，类名、方法名与此处对应。
运行：python -I mshd_ref.py <region.csv>
"""
import csv
import hashlib
import json
import re
import sys
from dataclasses import dataclass, field
from datetime import datetime, timedelta
from decimal import Decimal, InvalidOperation

# ---------------- M10 字典（第5.4节初始数据） ----------------
SOURCES = {'100', '101', '120', '121', '140', '141', '142', '180', '181', '199',
           '200', '201', '202', '203', '204', '205', '300'}
CARRIERS = {  # 载体码 -> (名称, 允许扩展名；None 表示不限)
    '0': ('文字', set()),
    '1': ('图像', {'jpg', 'jpeg', 'png', 'bmp', 'gif', 'tif', 'tiff'}),
    '2': ('音频', {'mp3', 'wav', 'aac', 'amr', 'm4a'}),
    '3': ('视频', {'mp4', 'avi', 'mov', 'mkv', 'flv'}),
    '4': ('其他', None),
}
DISASTER_TYPES = {'101'} | {f'2{s:02d}' for s in range(1, 4)} | {f'3{s:02d}' for s in range(1, 6)} \
    | {f'4{s:02d}' for s in range(1, 8)} | {f'5{s:02d}' for s in range(1, 8)}
LEVELS = {'无', '轻微', '中等', '严重', '特别严重'}
AREA = {'平方米': Decimal(1), 'm2': Decimal(1), '㎡': Decimal(1), '平方千米': Decimal(10**6), '平方公里': Decimal(10**6)}
MONEY = {'元': Decimal(1), '万元': Decimal(10**4), '亿元': Decimal(10**8)}
LENGTH = {'千米': Decimal(1), '公里': Decimal(1), 'km': Decimal(1)}
# (大类, 指标码) -> (名称, 值类型, {单位: 换算到基准单位的系数}, 缺省单位)
INDICATORS = {
    ('1', '001'): ('地理位置', 'TEXT', {}, None),
    ('1', '002'): ('时间', 'DATETIME', {}, None),
    ('1', '003'): ('震级', 'MAGNITUDE', {'级': Decimal(1), 'M': Decimal(1)}, '级'),
    ('1', '004'): ('震源深度', 'DECIMAL', LENGTH, None),
    ('1', '005'): ('烈度', 'INTENSITY', {'度': Decimal(1)}, '度'),
    ('2', '001'): ('受灾人数', 'COUNT', {'人': Decimal(1)}, '人'),
    ('2', '002'): ('受灾程度', 'LEVEL', {}, None),
    ('3', '001'): ('一般损坏面积', 'DECIMAL', AREA, None),
    ('3', '002'): ('严重损坏面积', 'DECIMAL', AREA, None),
    ('3', '003'): ('受灾程度', 'LEVEL', {}, None),
    ('4', '001'): ('受灾设施数', 'COUNT', {'个': Decimal(1), '处': Decimal(1), '座': Decimal(1), '条': Decimal(1), '台': Decimal(1)}, '个'),
    ('4', '002'): ('受灾范围', 'TEXT', {}, None),
    ('4', '003'): ('受灾程度', 'LEVEL', {}, None),
    ('5', '001'): ('灾害损失', 'DECIMAL', MONEY, None),
    ('5', '002'): ('灾害范围', 'TEXT', {}, None),
    ('5', '003'): ('受灾程度', 'LEVEL', {}, None),
}
REGIONS = set()


def load_regions(path):
    with open(path, encoding='utf-8') as f:
        for row in csv.reader(f):
            REGIONS.add(row[0])


# ---------------- M01 ValueUnitSplitter ----------------
NUM_UNIT = re.compile(r'^\s*([+-]?\d+(?:\.\d+)?)\s*(\S.*?)?\s*$')


def split_value_unit(description):
    """描述列拆分为(值, 单位)。不能识别为“数值+单位”时整体作为值，单位为空。"""
    if description is None or description.strip() == '':
        return None, None
    m = NUM_UNIT.match(description)
    if m:
        return m.group(1), (m.group(2) or None)
    return description.strip(), None


# ---------------- M02 MshdCode / CodeValidator ----------------
@dataclass
class ValidationResult:
    level: str                      # PASS / HARD / WARN
    errors: list = field(default_factory=list)   # [(segment, reason)]
    value_num: Decimal = None
    unit: str = None


def parse(raw):
    """拆分36位编码。前置条件：已通过长度与字符检查。"""
    return {'region': raw[0:12], 'quake_time': raw[12:26], 'source': raw[26:29],
            'carrier': raw[29], 'major': raw[30], 'sub': raw[31:33], 'indicator': raw[33:36]}


def validate(raw, value=None, unit=None, filename=None, received_at=None):
    errs = []
    if raw is None or len(raw) != 36:
        return ValidationResult('HARD', [('LENGTH', f'长度为{0 if raw is None else len(raw)}位，应为36位')])
    if not raw.isdigit():
        return ValidationResult('HARD', [('CHARSET', '含非数字字符')])
    s = parse(raw)
    if s['region'] not in REGIONS:
        errs.append(('REGION', f'地区码{s["region"]}不在地区字典中'))
    try:
        qt = datetime.strptime(s['quake_time'], '%Y%m%d%H%M%S')
        if received_at and qt > received_at:
            errs.append(('QUAKE_TIME', '地震时间晚于接收时间'))
    except ValueError:
        errs.append(('QUAKE_TIME', f'{s["quake_time"]}不是有效的日期时间'))
    if s['source'] not in SOURCES:
        errs.append(('SOURCE', f'来源码{s["source"]}不在来源字典中'))
    if s['carrier'] not in CARRIERS:
        errs.append(('CARRIER', f'载体码{s["carrier"]}不在载体字典中'))
    if s['major'] + s['sub'] not in DISASTER_TYPES:
        errs.append(('DISASTER_TYPE', f'灾情类别{s["major"]}{s["sub"]}不合法'))
    ind = INDICATORS.get((s['major'], s['indicator']))
    if ind is None:
        errs.append(('INDICATOR', f'指标{s["indicator"]}不适用于大类{s["major"]}'))
    if errs:
        return ValidationResult('HARD', errs)
    # ---- 内容检查（编码合法后才进行） ----
    if filename is not None:                       # 媒体记录
        stem, _, ext = filename.rpartition('.')
        if raw not in stem:
            return ValidationResult('HARD', [('FILE_NAME', '文件名中的编码与记录不一致')])
        allowed = CARRIERS[s['carrier']][1]
        if allowed is not None and ext.lower() not in allowed:
            return ValidationResult('WARN', [('FILE_TYPE', f'扩展名.{ext}与载体“{CARRIERS[s["carrier"]][0]}”不符')])
        return ValidationResult('PASS')
    if s['carrier'] != '0':
        return ValidationResult('HARD', [('CARRIER', '非文字载体须随附媒体文件')])
    if value is None or str(value).strip() == '':
        return ValidationResult('HARD', [('VALUE', '缺少指标值')])
    name, vtype, units, default_unit = ind
    return check_value(vtype, units, default_unit, str(value).strip(), unit)


def check_value(vtype, units, default_unit, value, unit):
    if vtype in ('TEXT', 'DATETIME'):
        return ValidationResult('PASS', unit=unit)
    if vtype == 'LEVEL':
        return ValidationResult('PASS') if value in LEVELS else ValidationResult('WARN', [('VALUE', f'“{value}”不是程度等级字典值')])
    try:
        num = Decimal(value)
    except InvalidOperation:
        return ValidationResult('WARN', [('VALUE', f'“{value}”不是数值')])
    if unit is None:
        if default_unit is None:
            return ValidationResult('WARN', [('UNIT', '缺少单位')], value_num=num)
        unit = default_unit
    if unit not in units:
        return ValidationResult('WARN', [('UNIT', f'单位“{unit}”不适用于该指标')], value_num=num, unit=unit)
    if num < 0:
        return ValidationResult('WARN', [('VALUE', '数值为负')], value_num=num, unit=unit)
    if vtype == 'COUNT' and num != num.to_integral_value():
        return ValidationResult('WARN', [('VALUE', '人数或设施数应为整数')], value_num=num, unit=unit)
    if vtype == 'MAGNITUDE' and num > 10:
        return ValidationResult('WARN', [('VALUE', '震级超出0至10')], value_num=num, unit=unit)
    if vtype == 'INTENSITY' and not (1 <= num <= 12 and num == num.to_integral_value()):
        return ValidationResult('WARN', [('VALUE', '烈度应为1至12的整数')], value_num=num, unit=unit)
    return ValidationResult('PASS', value_num=num, unit=unit)


def decode(raw):
    s = parse(raw)
    return {'region': s['region'], 'quake_time': datetime.strptime(s['quake_time'], '%Y%m%d%H%M%S'),
            'source': s['source'], 'carrier': CARRIERS[s['carrier']][0],
            'disaster_type': s['major'] + s['sub'], 'indicator': INDICATORS[(s['major'], s['indicator'])][0]}


# ---------------- M04 EffectiveTimeCalculator / LiveWindow ----------------
FUTURE_TOLERANCE = timedelta(minutes=5)


def effective_time(observed, reported, received):
    """返回(时效时间, 依据, 是否未来时间)。"""
    if observed is not None:
        t, basis = observed, '观测'
    elif reported is not None:
        t, basis = reported, '上报'
    else:
        t, basis = received, '接收'
    return t, basis, t > received + FUTURE_TOLERANCE


def in_live_window(effective_at, now, window_days):
    return now - timedelta(days=window_days) <= effective_at <= now


# ---------------- M03 VersionSelector ----------------
def select_current(versions):
    """versions: [(version_no, effective_at, quality)]，返回当前版本号。"""
    if not versions:
        return None
    valid = [v for v in versions if v[2] == '有效']
    pool = valid or versions
    return max(pool, key=lambda v: (v[1], v[0]))[0]


# ---------------- M01 IdempotencyDecider ----------------
def content_hash(items):
    canon = [{k: (v.strip() if isinstance(v, str) else v) for k, v in sorted(it.items())} for it in sorted(items, key=lambda x: x['line_no'])]
    return hashlib.sha256(json.dumps(canon, ensure_ascii=False, separators=(',', ':')).encode('utf-8')).hexdigest()


def decide_request(store, provider, request_no, h):
    old = store.get((provider, request_no))
    if old is None:
        store[(provider, request_no)] = h
        return 'NEW'
    return 'REPLAY' if old == h else 'CONFLICT'


# ---------------- M07 UnitNormalizer ----------------
def normalize(major, indicator, value_num, unit):
    _, vtype, units, _ = INDICATORS[(major, indicator)]
    base = next((u for u, k in units.items() if k == 1), unit)
    if vtype == 'COUNT':            # 计数类不换算，不同计量单位分列
        return value_num, unit
    return value_num * units[unit], base


# ======================== 单元测试用例（第6章） ========================
SAMPLE = '632626200206202105220204001010302001'
RECV = datetime(2026, 11, 5, 10, 0, 0)


def cases():
    T = []
    def add(cid, desc, actual, expect):
        T.append((cid, desc, actual, expect))
    # MshdCode / CodeValidator
    r = validate(SAMPLE, '500', '平方米', received_at=RECV)
    add('UT-M02-01', '样例编码＋500平方米', (r.level, r.unit, str(r.value_num)), ('PASS', '平方米', '500'))
    d = decode(SAMPLE)
    add('UT-M02-02', '样例解码', (d['region'], d['quake_time'].isoformat(sep=' '), d['source'], d['carrier'], d['disaster_type'], d['indicator']),
        ('632626200206', '2021-05-22 02:04:00', '101', '文字', '302', '一般损坏面积'))
    add('UT-M02-03', '35位编码', validate(SAMPLE[:-1], '1', '人').errors[0][0], 'LENGTH')
    add('UT-M02-04', '37位编码', validate(SAMPLE + '1', '1', '人').errors[0][0], 'LENGTH')
    add('UT-M02-05', '含字母', validate(SAMPLE[:-1] + 'A', '1', '人').errors[0][0], 'CHARSET')
    bad_region = '130127200206' + SAMPLE[12:]
    add('UT-M02-06', '地区码130127200206（教师样例）', [e[0] for e in validate(bad_region, '500', '平方米').errors], ['REGION'])
    bad_time = SAMPLE[:12] + '20210231020400' + SAMPLE[26:]
    add('UT-M02-07', '2月31日', [e[0] for e in validate(bad_time, '500', '平方米').errors], ['QUAKE_TIME'])
    future = SAMPLE[:12] + '20270101000000' + SAMPLE[26:]
    add('UT-M02-08', '地震时间晚于接收时间', [e[0] for e in validate(future, '500', '平方米', received_at=RECV).errors], ['QUAKE_TIME'])
    multi = SAMPLE[:26] + '999' + '7' + '306001'
    add('UT-M02-09', '来源、载体、类别同时错误', [e[0] for e in validate(multi, '1', '人').errors], ['SOURCE', 'CARRIER', 'DISASTER_TYPE'])
    bad_ind = SAMPLE[:30] + '302004'
    add('UT-M02-10', '房屋破坏没有指标004', [e[0] for e in validate(bad_ind, '1', '平方米').errors], ['INDICATOR'])
    people = SAMPLE[:30] + '203001'
    add('UT-M02-11', '失踪人数填“500平方米”（教师样例）', (validate(people, '500', '平方米').level, validate(people, '500', '平方米').errors[0][0]), ('WARN', 'UNIT'))
    add('UT-M02-12', '受灾人数缺省单位', (validate(people, '12', None).level, validate(people, '12', None).unit), ('PASS', '人'))
    add('UT-M02-13', '受灾人数为小数', validate(people, '12.5', '人').level, 'WARN')
    add('UT-M02-14', '受灾人数为负', validate(people, '-3', '人').level, 'WARN')
    add('UT-M02-15', '面积缺少单位', validate(SAMPLE, '500', None).errors[0][0], 'UNIT')
    add('UT-M02-16', '文字记录缺少指标值', validate(SAMPLE, None, None).level, 'HARD')
    add('UT-M02-17', '程度等级为“严重”', validate(SAMPLE[:30] + '303003', '严重', None).level, 'PASS')
    add('UT-M02-18', '程度等级为“很严重”', validate(SAMPLE[:30] + '303003', '很严重', None).level, 'WARN')
    audio = SAMPLE[:29] + '2' + SAMPLE[30:]
    add('UT-M02-19', '音频载体用.mp4（教师样例）', validate(audio, filename=audio + '.mp4').errors[0][0], 'FILE_TYPE')
    add('UT-M02-20', '文件名编码与记录不符', validate(audio, filename=SAMPLE + '.mp3').level, 'HARD')
    add('UT-M02-21', '前导零编码保持字符串', parse('0' * 11 + '1' + SAMPLE[12:])['region'], '000000000001')
    # ValueUnitSplitter
    add('UT-M01-01', '“500平方米”拆分', split_value_unit('500平方米'), ('500', '平方米'))
    add('UT-M01-02', '“ 12 人 ”拆分', split_value_unit(' 12 人 '), ('12', '人'))
    add('UT-M01-03', '“严重”不拆分', split_value_unit('严重'), ('严重', None))
    add('UT-M01-04', '“3.5”无单位', split_value_unit('3.5'), ('3.5', None))
    add('UT-M01-05', '空描述', split_value_unit('  '), (None, None))
    # 幂等判定
    st = {}
    items = [{'line_no': 1, 'business_code': SAMPLE, 'indicator_value': '500', 'unit': '平方米'}]
    h1 = content_hash(items)
    h2 = content_hash([{'line_no': 1, 'business_code': SAMPLE, 'indicator_value': ' 500 ', 'unit': '平方米'}])
    h3 = content_hash([{'line_no': 1, 'business_code': SAMPLE, 'indicator_value': '600', 'unit': '平方米'}])
    add('UT-M01-06', '首次请求', decide_request(st, 7, 'R1', h1), 'NEW')
    add('UT-M01-07', '同号同内容（仅空白不同）重放', decide_request(st, 7, 'R1', h2), 'REPLAY')
    add('UT-M01-08', '同号不同内容', decide_request(st, 7, 'R1', h3), 'CONFLICT')
    add('UT-M01-09', '其他提供方使用相同请求号', decide_request(st, 8, 'R1', h3), 'NEW')
    # EffectiveTimeCalculator / LiveWindow
    obs, rep = datetime(2026, 11, 5, 9, 0), datetime(2026, 11, 5, 9, 30)
    add('UT-M04-01', '有观测时间', effective_time(obs, rep, RECV)[:2], (obs, '观测'))
    add('UT-M04-02', '仅有上报时间', effective_time(None, rep, RECV)[:2], (rep, '上报'))
    add('UT-M04-03', '两者都缺失', effective_time(None, None, RECV)[:2], (RECV, '接收'))
    add('UT-M04-04', '观测时间超前接收时间1小时', effective_time(RECV + timedelta(hours=1), None, RECV)[2], True)
    add('UT-M04-05', '超前4分钟（时钟误差内）', effective_time(RECV + timedelta(minutes=4), None, RECV)[2], False)
    now = datetime(2026, 11, 5, 12, 0)
    add('UT-M04-06', '恰好now-30天（下边界）', in_live_window(now - timedelta(days=30), now, 30), True)
    add('UT-M04-07', '早于下边界1秒', in_live_window(now - timedelta(days=30, seconds=1), now, 30), False)
    add('UT-M04-08', 'T改为7天后，10天前的记录', in_live_window(now - timedelta(days=10), now, 7), False)
    # VersionSelector
    t1, t2 = datetime(2026, 11, 1), datetime(2026, 11, 2)
    add('UT-M03-01', '迟到报送：v2时效更早', select_current([(1, t2, '有效'), (2, t1, '有效')]), 1)
    add('UT-M03-02', '时效相同取版本号大者', select_current([(1, t1, '有效'), (2, t1, '有效')]), 2)
    add('UT-M03-03', '较新版本待校核', select_current([(1, t1, '有效'), (2, t2, '待校核')]), 1)
    add('UT-M03-04', '全部待校核时取最新', select_current([(1, t1, '待校核'), (2, t2, '待校核')]), 2)
    # UnitNormalizer
    add('UT-M07-01', '0.5平方公里换算', normalize('3', '001', Decimal('0.5'), '平方公里'), (Decimal('500000.0'), '平方米'))
    add('UT-M07-02', '3万元换算', normalize('5', '001', Decimal('3'), '万元'), (Decimal('30000'), '元'))
    add('UT-M07-03', '设施数“处”不换算', normalize('4', '001', Decimal('2'), '处'), (Decimal('2'), '处'))
    return T


METHOD = [('UT-M02-02', 'CodeDecoder.decode'), ('UT-M02-21', 'MshdCode.parse'),('UT-M02-(19|20)', 'CodeValidator.validateMedia'),
          ('UT-M02', 'CodeValidator.validateText'),
          ('UT-M01-0[1-5]', 'ValueUnitSplitter.split'), ('UT-M01', 'IngestService.accept（幂等判定）'),
          ('UT-M04-0[1-5]', 'EffectiveTimeCalculator.calculate'), ('UT-M04', 'TimeWindow.contains'),
          ('UT-M03', 'VersionSelector.select'), ('UT-M07', 'UnitNormalizer.normalize')]


def show(v):
    if isinstance(v, tuple):
        return '，'.join(show(x) for x in v)
    if isinstance(v, list):
        return '、'.join(show(x) for x in v)
    if isinstance(v, datetime):
        return v.strftime('%Y-%m-%d %H:%M')
    if v is None:
        return '空'
    if v is True:
        return '是'
    if v is False:
        return '否'
    return str(v)


if __name__ == '__main__':
    sys.stdout.reconfigure(encoding='utf-8')
    load_regions(sys.argv[1])
    ok = 0
    rows = cases()
    md = ['| 编号 | 被测方法 | 场景 | 预期结果 | 参考实现 |', '| --- | --- | --- | --- | --- |']
    for cid, desc, actual, expect in rows:
        passed = actual == expect
        ok += passed
        method = next(m for pat, m in METHOD if re.match(pat, cid))
        md.append(f'| {cid} | {method} | {desc} | {show(expect)} | {"通过" if passed else "失败：" + show(actual)} |')
        print(f'{"通过" if passed else "失败"}\t{cid}\t{desc}\t实际={actual!r}' + ('' if passed else f'\t预期={expect!r}'))
    print(f'合计 {len(rows)} 条，通过 {ok} 条，地区字典 {len(REGIONS)} 行')
    if len(sys.argv) > 2:
        with open(sys.argv[2], 'w', encoding='utf-8') as f:
            f.write('\n'.join(md) + '\n')
    sys.exit(0 if ok == len(rows) else 1)
