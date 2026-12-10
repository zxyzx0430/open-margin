"""Typed item models for the batch ledger tools.

Why these exist
---------------
``list[dict]`` told an agent nothing: it had to read prose to discover that a
create item needs ``timestamp_ms`` and that an update item needs ``id`` instead
of ``tx_id``. The schemas below are the contract, and the servers validate the
same models, so the published shape cannot drift from what is enforced.

Transaction fields share constraints with the single-entry ledger models.
"""
from __future__ import annotations

from typing import Annotated

from pydantic import BaseModel, ConfigDict, Field

from integration import Edit
from wallos_ledger import LedgerCurrency, LedgerDirection, ManualAmount, ManualTimestamp, MerchantName


class CreateItem(BaseModel):
    """One new ledger row inside create_transactions."""
    model_config = ConfigDict(extra="forbid")

    timestamp_ms: ManualTimestamp = Field(
        description="Actual event time in epoch milliseconds, Asia/Shanghai.")
    amount_cents: ManualAmount = Field(
        description="Positive integer cents. Direction carries the sign; never send a negative.")
    direction: LedgerDirection = Field(default="EXPENSE", description="EXPENSE or INCOME.")
    currency: LedgerCurrency = "CNY"
    category: str = Field(
        default="OTHER", max_length=64,
        description="Category key or display name. Must already exist in the ledger.")
    merchant: MerchantName = ""


class UpdateItem(Edit):
    """One existing ledger row inside update_transactions.

    ``id`` is the ledger primary key (the same value list_transactions returns
    as ``id``). At least one editable field must be present.
    """
    model_config = ConfigDict(extra="forbid")

    id: int = Field(gt=0, strict=True, description="Ledger row id to update.")
    category: str | None = Field(default=None, max_length=64)


class TagItem(BaseModel):
    """One row inside tag_transactions."""
    model_config = ConfigDict(extra="forbid")

    id: int = Field(gt=0, strict=True, description="Ledger row id to tag.")
    add_tags: list[Annotated[str, Field(min_length=1, max_length=40)]] | None = None
    remove_tags: list[Annotated[str, Field(min_length=1, max_length=40)]] | None = None


RequestId = Annotated[str, Field(
    min_length=8, max_length=128, pattern=r"^[A-Za-z0-9._:-]+$",
    description="Idempotency key. Replaying it with identical items returns the first result "
                "instead of writing twice.")]


def to_payloads(items) -> list[dict]:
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
