"""Execute the actual Java report query against disposable PostgreSQL fixtures."""
from pathlib import Path
import re
import subprocess

source = Path("src/main/java/RuyiBang/ottPlatform/starcloset/StarClosetRetailerAnalyticsController.java").read_text()
match = re.search(r'var rows=jdbc\.query\("""(.*?)"""', source, re.S)
assert match, "Retailer report query not found"
query = match.group(1).strip()
assert query.count("?") == 2
query = query.replace("?", "(CURRENT_TIMESTAMP AT TIME ZONE 'UTC')::date-6", 1).replace("?", "(CURRENT_TIMESTAMP AT TIME ZONE 'UTC')::date", 1)
def psql(sql):
    return subprocess.check_output(["psql", "-X", "-A", "-t", "-v", "ON_ERROR_STOP=1", "-c", sql], text=True).strip()

empty = query.replace("day BETWEEN", "false AND day BETWEEN")
assert psql(empty) == "", "Expected empty report"
# Synthetic fixtures, transaction rolled back.
fixture = """
BEGIN;
INSERT INTO public.starcloset_retailer_click_daily(day,brand,match_type,clicks)
VALUES ((CURRENT_TIMESTAMP AT TIME ZONE 'UTC')::date,'report exact','EXACT',4),
       ((CURRENT_TIMESTAMP AT TIME ZONE 'UTC')::date,'report similar','SIMILAR',7);
SET LOCAL ROLE analytics_fixture_app;
"""
result = psql(fixture + query + "; ROLLBACK;")
rows = [line.split("|") for line in result.splitlines() if "|" in line]
by_brand = {r[0]:r for r in rows}
assert by_brand["report exact"][1:] == ["4","13","6","7"], rows
assert by_brand["report similar"][1:] == ["7","13","6","7"], rows
print("Actual retailer report SQL: empty result, both match types, totals and application-role read passed")
