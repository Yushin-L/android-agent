"""Regression contract: enabling floating chat must never take over the user's launcher."""
from pathlib import Path
import xml.etree.ElementTree as ET
root = Path(__file__).resolve().parents[1]
manifest = ET.parse(root / 'AndroidManifest.xml').getroot()
a = '{http://schemas.android.com/apk/res/android}'
assert not any(n.get(a+'name') == 'android.intent.category.HOME' for n in manifest.iter('category'))
assert any(n.get(a+'name') == 'android.permission.SYSTEM_ALERT_WINDOW' for n in manifest.findall('uses-permission'))
activities = {n.get(a+'name'): n for n in manifest.find('application').findall('activity')}
main = next(n for n in manifest.find('application').findall('activity-alias') if n.get(a+'name')=='.AgentActivity')
assert main.get(a+'targetActivity')=='.SharedHomeActivity'
panel=activities['.FloatingChatActivity']
assert any(n.get(a+'name') == 'android.intent.category.LAUNCHER' for n in main.iter('category'))
assert activities['.NativeInteractionActivity'].get(a+'exported')=='false'
assert activities['.SharedChatActivity'].get(a+'exported')=='false'
assert panel.get(a+'exported') == 'false' and not panel.findall('intent-filter')
assert panel.get(a+'excludeFromRecents') == 'true'
assert panel.get(a+'taskAffinity') != manifest.get('package')
assert panel.get(a+'windowSoftInputMode') == 'adjustResize'
styles = ET.parse(root / 'res/values/styles.xml').getroot()
style = next(n for n in styles if n.get('name') == 'FloatingChatTheme')
assert any(n.get('name') == 'android:windowIsTranslucent' and n.text == 'true' for n in style)
print('PASS floating manifest: no HOME takeover, private separate panel, launcher retained, overlay permission and translucent theme')
