from pathlib import Path
import xml.etree.ElementTree as E
root=Path(__file__).resolve().parents[3]/'app'; a='{http://schemas.android.com/apk/res/android}'
m=E.parse(root/'AndroidManifest.xml').getroot()
assert all(x.get(a+'name') != '.ConnectionProbeActivity' for x in m.find('application').findall('activity'))
s=(root/'src/dev/androidagent/probe/ConnectionProbeActivity.java').read_text()
assert 'addJavascriptInterface' not in s and 'handler.proceed' not in s
assert 'setAllowFileAccess(false)' in s and 'setAllowContentAccess(false)' in s
assert 'request.deny()' in s and 'web.destroy()' in s and 'MODE_PRIVATE' not in s
assert not any(x.get(a+'name') in ('android.permission.CAMERA','android.permission.RECORD_AUDIO') for x in m.findall('uses-permission'))
signal=(root/'src/dev/androidagent/probe/ConnectionSignal.java').read_text()
assert 'http://168.107.63.17/android-agent/connection-api' in signal
assert 'setInstanceFollowRedirects(false)' in signal and 'LIMIT=110000' in signal
assert 'connect-src \'self\'' in s and 'getQueryParameter("payload")' in s
security=E.parse(root/'res/xml/connection_network_security.xml').getroot()
assert security.find('base-config').get('cleartextTrafficPermitted')=='false'
assert security.find('domain-config/domain').text=='168.107.63.17'
print('PASS retired WebView probe, packaged assets + fixed bounded signaling transport, no Java bridge/file/content/media access, no TLS bypass or new camera/microphone permission. Static check, not Android execution.')
