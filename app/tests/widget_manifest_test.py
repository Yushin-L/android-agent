from pathlib import Path
import xml.etree.ElementTree as E
root=Path(__file__).resolve().parents[1]; a='{http://schemas.android.com/apk/res/android}'
m=E.parse(root/'AndroidManifest.xml').getroot();app=m.find('application')
assert not any(c.get(a+'name')=='android.intent.category.HOME' for c in m.iter('category'))
r=next(x for x in app.findall('receiver') if x.get(a+'name')=='.ChatWidget');assert r.get(a+'exported')=='false'
s=next(x for x in app.findall('service') if x.get(a+'name')=='.WidgetRowsService');assert s.get(a+'permission')=='android.permission.BIND_REMOTEVIEWS'
c=next(x for x in app.findall('activity') if x.get(a+'name')=='.WidgetComposeActivity');assert c.get(a+'exported')=='false';assert c.get(a+'taskAffinity')!=m.get('package');assert c.get(a+'windowSoftInputMode')=='adjustResize'
w=E.parse(root/'res/xml/chat_widget.xml').getroot();assert w.get(a+'resizeMode')=='horizontal|vertical';assert w.get(a+'widgetCategory')=='home_screen'
l=E.parse(root/'res/layout/chat_widget.xml').getroot();assert list(l.iter('ListView'));assert not list(l.iter('EditText'))
print('PASS widget contracts: resizable scrollable home widget, private input Activity, protected collection service; no launcher takeover')
