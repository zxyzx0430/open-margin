"""单一份审核状态词表：同步推送、网页审核、账本接口共用。

任何写入口在落库前都必须用这里的 [ReviewStatusValue] / [ALL] 校验；
新增状态时只改这一处，再同步修改 Android 的 ReviewStatus.kt。
"""
from typing import Literal, get_args

# Pydantic 的 Literal 需要字面量参数，同时它也是唯一来源：
# ALL 从它派生，避免“校验用的集合”和“文档里的集合”各写一份。
ReviewStatusValue = Literal[
    "unverified",
    "confirmed",
    "excluded",
    "transfer",
    "refund",
    "possible_duplicate",
    "duplicate",
]

UNVERIFIED = "unverified"
CONFIRMED = "confirmed"
EXCLUDED = "excluded"
TRANSFER = "transfer"
REFUND = "refund"
POSSIBLE_DUPLICATE = "possible_duplicate"
DUPLICATE = "duplicate"

#: 全部合法审核状态：可存、可同步、可备份恢复。
ALL = frozenset(get_args(ReviewStatusValue))
