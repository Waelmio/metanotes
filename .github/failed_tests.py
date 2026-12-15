"""Lists the tests that failed as messages on the GitHub run's page, so nobody has to search the log."""
import glob
import xml.etree.ElementTree as ET

files = glob.glob("*/build/test-results/**/*.xml", recursive=True) + glob.glob("*/build/outputs/androidTest-results/**/*.xml", recursive=True)
for file in files:
    for case in ET.parse(file).getroot().iter("testcase"):
        for problem in list(case.findall("failure")) + list(case.findall("error")):
            text = (problem.get("message") or problem.text or "failed").strip().splitlines()[0][:300]
            text = text.replace("%", "%25")
            print(f"::error title=Failed test::{case.get('classname')}.{case.get('name')}: {text}")
