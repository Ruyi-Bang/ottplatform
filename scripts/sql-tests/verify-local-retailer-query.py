"""Validate the actual local retailer lookup on disposable synthetic tables."""
from pathlib import Path
import re
import subprocess
source=Path("src/main/java/RuyiBang/ottPlatform/starcloset/StarClosetRetailerDiscoveryController.java").read_text()
part=source.split("public ResponseEntity<Result> discoverLocal",1)[1]
query=re.search(r'jdbc\.queryForList\("""(.*?)"""',part,re.S).group(1).strip()
assert query.count("?")==6
fixture="""
BEGIN;
CREATE TEMP TABLE starcloset_item_draft(id int, item_name text, category text, brand text, color text, retailer_url text, match_type text);
CREATE TEMP TABLE starcloset_published_item(id int);
INSERT INTO starcloset_item_draft VALUES
(1,'Dress','APPAREL','Acme','Red','https://example.org/one','EXACT'),
(2,'Dress','APPAREL','Other','Blue','https://example.org/two','SIMILAR'),
(3,'Dress','BAGS','Acme','Red','https://example.org/wrong-category','SIMILAR'),
(4,'Dress','APPAREL','Acme','Red','https://example.org/private','SIMILAR'),
(5,'Dress','APPAREL','Acme','Red','https://example.org/unreviewed',NULL);
INSERT INTO starcloset_published_item VALUES (1),(2),(3),(5);
"""
def run(brand,color):
    q=query
    for value in ['Dress','APPAREL',brand,brand,color,color]:
        q=q.replace("?", "'"+value+"'",1)
    result=subprocess.check_output(["psql","-X","-q","-A","-t","-v","ON_ERROR_STOP=1","-c",fixture+q+"; ROLLBACK;"],text=True)
    return result.strip().splitlines()
assert run('','')==['Dress|https://example.org/one','Dress|https://example.org/two']
assert run('Acme','Red')==['Dress|https://example.org/one']
assert run('Missing','')==[]
print('Local retailer SQL: published-only, category, optional brand/color and reviewed match filters passed')
