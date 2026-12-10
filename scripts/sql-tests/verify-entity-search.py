"""Run the actual entity search SQL against disposable PostgreSQL fixtures."""
from pathlib import Path
import re
import subprocess

source = Path("src/main/java/RuyiBang/ottPlatform/starcloset/StarClosetPublishedController.java").read_text()
query = re.search(r'return jdbc\.query\("""(\s*WITH hits AS .*?)"""', source, re.S).group(1)
placeholder = r"'(?:''|[^'])*'|\?"
assert sum(m.group() == "?" for m in re.finditer(placeholder, query)) == 4
fixture = """
BEGIN;
CREATE TEMP TABLE starcloset_published_item(id uuid,event_id uuid,celebrity text,event_name text,item_name text,brand text,category text);
CREATE TEMP TABLE starcloset_item_draft(id uuid,retailer_url text,match_type text);
INSERT INTO starcloset_published_item VALUES
('00000000-0000-0000-0000-000000000001','00000000-0000-0000-0000-000000000002','Example Person','Example Gala','Example Coat','Example Brand','APPAREL');
INSERT INTO starcloset_item_draft VALUES
('00000000-0000-0000-0000-000000000001','https://example.com/coat','EXACT'),
('00000000-0000-0000-0000-000000000003','https://private.example/hidden','EXACT');
"""
def search(kind, term):
    args = iter([kind,kind,term,term])
    sql = re.sub(placeholder,lambda m: "'" + next(args).replace("'","''") + "'" if m.group()=="?" else m.group(),query)
    output = subprocess.check_output(["psql","-X","-q","-A","-t","-v","ON_ERROR_STOP=1","-c",fixture+sql+"; ROLLBACK;"],text=True)
    return [line.split("|") for line in output.splitlines() if "|" in line]

for kind,term in [("celebrity","example"),("event","gala"),("item","coat"),("brand","brand"),("category","apparel"),("retailer","example.com")]:
    rows=search(kind,term)
    assert len(rows)==1 and rows[0][0]==kind, rows
    if kind in ("item","category","retailer"):
        assert rows[0][4]=="00000000-0000-0000-0000-000000000001",rows
assert not search("retailer","private.example")
assert not search("celebrity","coat")
assert {row[0] for row in search("all","example")}=={"celebrity","event","item","brand","retailer"}
print("Published entity search SQL fixtures passed")
