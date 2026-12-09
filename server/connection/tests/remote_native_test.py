from pathlib import Path
import xml.etree.ElementTree as E
app=Path(__file__).resolve().parents[3]/'app'
a='{http://schemas.android.com/apk/res/android}'
m=E.parse(app/'AndroidManifest.xml').getroot()
assert all(x.get(a+'name') != '.RemoteAgentActivity' for x in m.find('application').findall('activity'))
s=(app/'src/dev/androidagent/probe/RemoteAgentHost.java').read_text()
for value in ['setAllowFileAccess(false)','setAllowContentAccess(false)','MIXED_CONTENT_NEVER_ALLOW','Uri.parse(ORIGIN)','frame-src \'none\'','forwardSecure','expected.start(command','owner.equals(agent.store.owner(target))','setPositiveButton','new WebView(service)','void detach(Activity activity)','if(!active()&&!remembering())service.closeRemote()','grant.revoke()']:
 assert value in s,value
for value in ['addJavascriptInterface','handler.proceed','setWebContentsDebuggingEnabled','setPolicy(','credentials.','\.rpc(']:
 assert value not in s,value
bridge=(app/'src/dev/androidagent/probe/ConnectionSignal.java').read_text()
assert 'https://168.107.63.17/android-agent/connection-api' in bridge
print('PASS remote packaged-only WebView, retired activity, explicit native approval, scoped existing AgentService entry and revocation boundaries (static)')

activity=(app/'src/dev/androidagent/probe/RemoteAgentActivity.java').read_text()
service=(app/'src/dev/androidagent/probe/AgentService.java').read_text()
lifetime=(app/'src/dev/androidagent/probe/AgentLifetime.java').read_text()
assert 'host.detach(this)' in activity and 'grant.revoke()' not in activity
assert 'private RemoteAgentHost remote' in service and 'previous.destroy()' in service
assert 'generation++;closeRemote()' in service and 'onDestroy(){closeRemote()' in service
assert 'if(!foreground||screen==null||grant!=null' in s
command=s[s.index('private void command('):s.index('private static String safe')]
assert 'expected.active(SystemClock.elapsedRealtime())' in command and '!foreground' not in command
assert 'pendingWork()>0||service.remoteAwake()' in lifetime and 'PC 연결 해제' in lifetime
assert 'RemoteSession.failureCode(error)' in s
print('PASS service-owned approved transport, UI detachment, native approval gate, explicit stop/expiry and bounded wake ownership (static; not Android lifecycle execution)')
