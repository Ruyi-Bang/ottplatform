"""Execute the actual duplicate-photo preflight lookup in disposable temp tables."""
from pathlib import Path
import re
import subprocess

source=Path("src/main/java/RuyiBang/ottPlatform/starcloset/StarClosetDraftController.java").read_text()
review=source.split('public ResponseEntity<DuplicatePhotoReview> duplicatePhotoReview',1)[1].split('@GetMapping',1)[0]
match=re.search(r'connection\.prepareStatement\("""(.*?)"""',review,re.S)
assert 'statement.setFetchSize(2)' in review, 'Duplicate preview cursor must stay bounded'
assert 'readTransaction.execute' in review, 'Duplicate preview cursor requires a transaction'
assert match,"Duplicate preview SQL not found"
query=match.group(1).strip()
assert query.count("?")==3
person="00000000-0000-0000-0000-000000000001"
other="00000000-0000-0000-0000-000000000002"
query=query.replace("?",f"'{person}'::uuid",2).replace("?","25")
fixture="""
BEGIN;
CREATE TEMP TABLE starcloset_event_draft(id uuid PRIMARY KEY,celebrity_id uuid,event_date date,created_at timestamptz);
CREATE TEMP TABLE starcloset_source_photo(id uuid PRIMARY KEY,event_id uuid,preview_bytes bytea,preview_object_key text,created_at timestamptz);
CREATE TEMP TABLE starcloset_event_cover(event_id uuid PRIMARY KEY,preview_bytes bytea,preview_object_key text);
INSERT INTO starcloset_event_draft VALUES
 ('10000000-0000-0000-0000-000000000001','00000000-0000-0000-0000-000000000001','2026-02-01',now()),
 ('20000000-0000-0000-0000-000000000002','00000000-0000-0000-0000-000000000002','2026-12-01',now());
INSERT INTO starcloset_source_photo VALUES
 ('30000000-0000-0000-0000-000000000001','10000000-0000-0000-0000-000000000001',decode('01','hex'),NULL,now()),
 ('30000000-0000-0000-0000-000000000002','10000000-0000-0000-0000-000000000001',NULL,'object-only',now()),
 ('30000000-0000-0000-0000-000000000003','10000000-0000-0000-0000-000000000001',decode(repeat('01',1048577),'hex'),NULL,now()),
 ('30000000-0000-0000-0000-000000000004','20000000-0000-0000-0000-000000000002',decode('02','hex'),NULL,now());
INSERT INTO starcloset_event_cover VALUES ('10000000-0000-0000-0000-000000000001',decode('03','hex'),NULL);
"""
def run(sql):
    output=subprocess.check_output(["psql","-X","-q","-A","-t","-v","ON_ERROR_STOP=1","-c",sql],text=True)
    return [line.split("|") for line in output.splitlines() if "|" in line]
def rows(extra=""):
    return run(fixture+extra+query+"; ROLLBACK;")
result=rows()
assert len(result)==4,result
assert all(r[0]=="10000000-0000-0000-0000-000000000001" for r in result),result
by_id={r[1]:r[2] for r in result}
assert by_id["cover"]=="\\x03",result
assert by_id["30000000-0000-0000-0000-000000000001"]=="\\x01",result
assert by_id["30000000-0000-0000-0000-000000000002"]=="",result
assert by_id["30000000-0000-0000-0000-000000000003"]=="",result
more=rows("""
INSERT INTO starcloset_source_photo
SELECT md5(n::text)::uuid,'10000000-0000-0000-0000-000000000001',decode('04','hex'),NULL,now()
FROM generate_series(1,30) n;
""")
assert len(more)==25,more
assert all(r[0]=="10000000-0000-0000-0000-000000000001" for r in more),more
print("Actual duplicate-photo SQL: celebrity scope, cover, missing and oversized previews, and scan limit passed")
