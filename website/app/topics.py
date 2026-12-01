"""What an SMS is about, like Inbox Tend's topic icons, but from keywords instead of AI: SMS are short and formulaic
(codes, bank alerts, deliveries), so rules are fast, free and private. Each message gets at most two topics."""
from __future__ import annotations

import re
from collections import Counter

# code -> (label, Font Awesome icon, keywords). Order matters: earlier topics win when more than two match.
TOPICS: dict[str, tuple[str, str, tuple[str, ...]]] = {
    'code': ('Verification codes', 'fa-key', ('验证码', '校验码', '动态码', '动态密码', '确认码', 'verification code',
                                             'security code', 'one-time', 'otp', 'passcode', 'your code')),
    'money': ('Money and banking', 'fa-sack-dollar', ('银行', '信用卡', '账单', '还款', '余额', '转账', '支付', '扣款', '入账',
                                                     '贷款', '理财', '消费', '尾号', '缴费', '欠款', 'bank', 'payment', 'balance',
                                                     'credit card', 'debit', 'invoice', 'paid')),
    'delivery': ('Orders and deliveries', 'fa-truck', ('快递', '物流', '取件', '包裹', '派送', '签收', '发货', '订单', '驿站',
                                                       '丰巢', '菜鸟', 'delivery', 'delivered', 'package', 'shipped', 'order')),
    'travel': ('Travel', 'fa-plane', ('航班', '机票', '登机', '列车', '高铁', '火车', '12306', '酒店', '入住', '值机', 'flight',
                                      'boarding', 'hotel', 'check-in', 'train')),
    'promo': ('Promotions', 'fa-tag', ('优惠', '折', '促销', '限时', '立减', '特价', '领取', '退订', '回t', '拒收', '回复r', '红包',
                                       '福利', '活动', '会员', 'sale', '% off', 'coupon', 'unsubscribe', 'reply stop', 'promo')),
    'carrier': ('Phone plan', 'fa-sim-card', ('话费', '流量', '套餐', '中国移动', '中国联通', '中国电信', '和多号', '来电名片',
                                              '充值', '欠费', '停机', 'data plan', 'top up', 'top-up', 'roaming')),
    'security': ('Account security', 'fa-shield-halved', ('异地登录', '修改密码', '重置密码', '密码已', '账户异常', '风险提示', '诈骗',
                                                           '冻结', '盗用', '安全提醒', 'password changed', 'password reset',
                                                           'suspicious', 'fraud', 'locked', 'sign-in attempt')),
    'health': ('Health', 'fa-heart-pulse', ('医院', '挂号', '就诊', '体检', '疫苗', '医保', '门诊', '药房', 'doctor', 'clinic',
                                           'pharmacy', 'prescription')),
    'official': ('Official', 'fa-scale-balanced', ('法院', '公安', '税务', '政务', '社保', '公积金', '交警', '违章', '12345',
                                                  '12123', '政府', 'court', 'tax', 'police', 'government')),
    'meeting': ('Appointments', 'fa-calendar-days', ('预约', '会议', '日程', '面试', '提醒您', '准时', 'appointment', 'meeting',
                                                    'interview', 'reminder', 'scheduled')),
}

_TOPIC_QUERY = re.compile(r'(?:^|\s)topic:([a-z_]+)', re.IGNORECASE)


def _pattern(words: tuple[str, ...]) -> re.Pattern:
    # English words match whole words only ("tax" not in "syntax"); Chinese has no spaces, so it matches anywhere.
    return re.compile('|'.join(rf'\b{re.escape(w)}\b' if w.isascii() and w[0].isalnum() and w[-1].isalnum() else re.escape(w)
                               for w in words))


_PATTERNS = {code: _pattern(words) for code, (_label, _icon, words) in TOPICS.items()}


def topics_for(body: str) -> list[str]:
    """Up to two topic codes for one SMS. None for private mode's ciphertext (the browser works them out)."""
    if (body or '').startswith('e1.'):
        return []
    text = (body or '').lower()
    return [code for code, pattern in _PATTERNS.items() if pattern.search(text)][:2]


def main_topics(bodies: list[str], limit: int = 2) -> list[str]:
    """A person's topics: the most common among their messages."""
    counts = Counter(code for body in bodies for code in topics_for(body))
    order = list(TOPICS)
    return [code for code, _n in sorted(counts.items(), key=lambda kv: (-kv[1], order.index(kv[0])))][:limit]


def split_query(q: str) -> tuple[str | None, str]:
    """`topic:money rent` -> ('money', 'rent'). Unknown topics are kept as plain text."""
    match = _TOPIC_QUERY.search(q or '')
    if not match or match.group(1).lower() not in TOPICS:
        return None, (q or '').strip()
    return match.group(1).lower(), (q[:match.start()] + ' ' + q[match.end():]).strip()


def catalog() -> list[dict]:
    """For the page: code, label and icon of every topic."""
    return [{'code': code, 'label': label, 'icon': icon} for code, (label, icon, _w) in TOPICS.items()]
