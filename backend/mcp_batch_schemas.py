"""Typed item models for the batch ledger tools.

Why these exist
---------------
``list[dict]`` told an agent nothing: it had to read prose to discover that a
create item needs ``timestamp_ms`` and that an update item needs ``id`` instead
of ``tx_id``. The schemas below are the contract, and the servers validate the
same models, so the published shape cannot drift from what is enforced.

Field constraints mirror ``wallos_ledger.NewEntry`` and ``integration.Edit``.
Keeping them in one place means a bounds change is made once.
"""
from __future__ import annotations

from typing import Annotated, Literal

from pydantic import BaseModel, ConfigDict, Field

# Same sets the server enforces. Kept as Literal so the schema carries an enum.
Direction = Literal["EXPENSE", "INCOME"]
Currency = Literal["CNY", "USD", "HKD", "EUR", "JPY", "GBP"]

# 2000-01-01 .. 2100-01-01 in epoch milliseconds. Matches NewEntry/Edit so
# out-of-range timestamps fail at the schema instead of mid-transaction.
TIMESTAMP_MIN = 946684800000
TIMESTAMP_MAX = 4102444800000


class CreateItem(BaseModel):
    """One new ledger row inside create_transactions."""
    model_config = ConfigDict(extra="forbid")

    timestamp_ms: int = Field(
        gt=TIMESTAMP_MIN, lt=TIMESTAMP_MAX,
        description="Actual event time in epoch milliseconds, Asia/Shanghai.")
    amount_cents: int = Field(
        gt=0, lt=100_000_000_000,
        description="Positive integer cents. Direction carries the sign; never send a negative.")
    direction: Direction = Field(default="EXPENSE", description="EXPENSE or INCOME.")
    currency: Currency = Field(default="CNY")
    category: str = Field(
        default="OTHER", max_length=64,
        description="Category key or display name. Must already exist in the ledger.")
    merchant: str = Field(default="", max_length=140)


class UpdateItem(BaseModel):
    """One existing ledger row inside update_transactions.

    ``id`` is the ledger primary key (the same value list_transactions returns
    as ``id``). At least one editable field must be present.
    """
    model_config = ConfigDict(extra="forbid")

    id: int = Field(gt=0, description="Ledger row id to update.")
    timestamp_ms: int | None = Field(default=None, gt=TIMESTAMP_MIN, lt=TIMESTAMP_MAX)
    amount_cents: int | None = Field(default=None, gt=0, le=100_000_000_000)
    merchant: str | None = Field(default=None, max_length=140)
    category: str | None = Field(default=None, max_length=64)

    def has_edit(self) -> bool:
        return any(v is not None for v in
                   (self.timestamp_ms, self.amount_cents, self.merchant, self.category))


class TagItem(BaseModel):
    """One row inside tag_transactions."""
    model_config = ConfigDict(extra="forbid")

    id: int = Field(gt=0, description="Ledger row id to tag.")
    add_tags: list[Annotated[str, Field(min_length=1, max_length=40)]] | None = None
    remove_tags: list[Annotated[str, Field(min_length=1, max_length=40)]] | None = None

    def has_change(self) -> bool:
        return bool(self.add_tags or self.remove_tags)


RequestId = Annotated[str, Field(
    min_length=8, max_length=128, pattern=r"^[A-Za-z0-9._:-]+$",
    description="Idempotency key. Replaying it with identical items returns the first result "
                "instead of writing twice.")]


def to_payloads(items, model: type[BaseModel]) -> list[dict]:
    """Convert incoming items into plain dicts for the batch engine.

    The published schema is the contract for a well-behaved client, but this
    conversion stays lenient on purpose: the batch engine already validates each
    item and reports *every* bad item at once with its index. Hard-validating
    here would collapse that into a single transport error and lose the indices,
    which is strictly worse for the agent fixing the call.

    A model instance (FastMCP coerces when it can) is dumped with
    ``exclude_unset`` so "field absent" stays distinct from "field set to null"
    for partial updates. A raw dict is passed through untouched.
    """
    payloads = []
    for item in items:
        if isinstance(item, BaseModel):
            payloads.append(item.model_dump(exclude_unset=True))
        elif isinstance(item, dict):
            payloads.append(dict(item))
        else:
            payloads.append(item)
    return payloads
