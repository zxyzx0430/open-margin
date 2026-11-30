"""Seal independently authored synthetic templates to a frozen candidate; never print cases."""
import argparse
from collections import Counter
import hashlib
import json
from pathlib import Path
import random
import secrets
import subprocess

OPS = {"screenshot", "notification", "sms", "voice"}
TOKENS = ("@AMOUNT@", "@OTHER@", "@SHOP@", "@GROSS@", "@DISCOUNT@", "@DAY@")
ROUTES = {"AUTO_BOOK", "ASK_USER", "WAIT_FOR_EVIDENCE", "IGNORE"}
def money(cents):
    return f"{cents//100}.{cents%100:02}"
def require(condition, message):
    if not condition:
        raise ValueError(message)
def canonical(value):
    return json.dumps(value,ensure_ascii=False,sort_keys=True,separators=(",",":"))

def build(templates, seed):
    require(isinstance(templates,list) and len(templates)==40, "requires exactly 40 families")
    require(len({x["family"] for x in templates})==40,"duplicate family")
    require(Counter(t["op"] for t in templates)=={op:10 for op in OPS},"requires ten families per channel")
    for op in OPS:
        ts=[t for t in templates if t["op"]==op]
        require(sum(t["is_bill"] is True for t in ts)>=5 and sum(t["is_bill"] is False for t in ts)>=3,"unbalanced families")
    rng=random.Random(seed)
    rows=[]
    seen=set()
    for i,t in enumerate(templates):
        op=t["op"]; positive=t["is_bill"]
        require(type(positive) is bool and type(t["preview"]) is bool,"nonboolean label")
        text=canonical([t["lines"],t["text"],t["title"]])
        require(any(token in text for token in TOKENS),"family cannot be varied")
        require(t["amount_mode"] in {"AMOUNT","NONE"},"invalid amount mode")
        require(t["direction"] in {"EXPENSE","INCOME","REFUND","TRANSFER","UNKNOWN","NONE"},"invalid direction")
        if t["amount_mode"]=="AMOUNT":
            require(positive and "@AMOUNT@" in text,"missing positive monetary oracle")
        if op=="screenshot":
            route=t["expected_action"]; bookings=t["booking_count"]
            require(isinstance(t["lines"],list) and len(t["lines"])>=2,"missing OCR lines")
            require(route in ROUTES and type(bookings) is int and bookings in {-1,0,1,2},"invalid screenshot label")
            require(positive==(route!="IGNORE"),"inconsistent screenshot label")
            require((route=="AUTO_BOOK" and bookings in {1,2} and not t["preview"]) or
                    (route!="AUTO_BOOK" and bookings==0),"inconsistent booking oracle")
        else:
            require(t["expected_action"]=="NONE" and t["booking_count"]==-1 and not t["preview"],"unexpected non-screenshot route")
            require(bool(t["text"].strip()),"missing text")
        for j in range(3):
            cents=rng.randint(101,50000)
            discount=rng.randint(101,5000)
            other=cents+rng.randint(102,5000)
            shop=rng.choice(["绛河","白沙","星野","春岚","霜桐","澄湾"])+rng.choice(["小馆","便利店","书屋","花店","茶室","修理铺"])+["东门店","南街店","西桥店"][j]
            replacements={"@AMOUNT@":money(cents),"@OTHER@":money(other),"@SHOP@":shop,
                          "@GROSS@":money(cents+discount),"@DISCOUNT@":money(discount),"@DAY@":f"2026-11-{17+j}"}
            def render(value):
                for key,val in replacements.items():value=value.replace(key,val)
                return value
            if op=="screenshot":
                inp={"op":op,"lines":[render(l) for l in t["lines"]],"preview":t["preview"]}
            elif op=="notification":
                require(t["pkg"] in {"com.tencent.mm","com.eg.android.AlipayGphone"},"unknown notification package")
                inp={"op":op,"pkg":t["pkg"],"title":render(t["title"]),"text":render(t["text"])}
            elif op=="sms":
                inp={"op":op,"sender":t["sender"],"text":render(t["text"])}
            else:
                inp={"op":op,"text":render(t["text"])}
            digest=hashlib.sha256(canonical(inp).encode()).hexdigest()
            require(digest not in seen,"duplicate expanded input")
            seen.add(digest)
            exp={"is_bill":positive}
            if t["amount_mode"]=="AMOUNT":exp["amount_cents"]=cents
            if t["direction"]!="NONE":exp["direction"]=t["direction"]
            if op=="screenshot":
                exp.update(expected_action=t["expected_action"],booking_count=t["booking_count"])
            rows.append({"id":f"blind-{i+1:02}-{j+1}","input":inp,"expected":exp})
    rng.shuffle(rows)
    return rows

def main():
    p=argparse.ArgumentParser(description=__doc__)
    p.add_argument("--author",type=Path,required=True)
    p.add_argument("--out",type=Path,required=True)
    a=p.parse_args()
    root=Path(subprocess.check_output(["git","rev-parse","--show-toplevel"],text=True).strip()).resolve()
    require(not a.out.resolve().is_relative_to(root),"blind inputs must remain outside repository")
    require(not a.author.resolve().is_relative_to(root),"author inputs must remain outside repository")
    require(not subprocess.check_output(["git","status","--porcelain"],cwd=root).strip(),"candidate must be clean before sealing")
    candidate=subprocess.check_output(["git","rev-parse","HEAD"],cwd=root,text=True).strip()
    raw=a.author.read_bytes()
    author=json.loads(raw)
    seed=secrets.randbits(256)
    cases=build(author["templates"],seed)
    envelope={"schema_version":1,"candidate_commit":candidate,"author_sha256":hashlib.sha256(raw).hexdigest(),
              "seed":f"{seed:064x}","families":40,"cases":cases}
    data=(canonical(envelope)+"\n").encode("utf-8")
    with a.out.open("xb") as f: f.write(data)
    print(json.dumps({"candidate_commit":candidate,"author_sha256":envelope["author_sha256"],
                      "manifest_sha256":hashlib.sha256(data).hexdigest(),"families":40,"cases":len(cases),
                      "channels":dict(Counter(row["input"]["op"] for row in cases))}))
if __name__=="__main__":
    main()
