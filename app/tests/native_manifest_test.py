from pathlib import Path
import xml.etree.ElementTree as ET
A='{http://schemas.android.com/apk/res/android}'
root=ET.parse('AndroidManifest.xml').getroot()
services={n.get(A+'name'):n for n in root.find('application').findall('service')}
access=services['.AgentAccessibilityService']
assert access.get(A+'permission')=='android.permission.BIND_ACCESSIBILITY_SERVICE'
assert access.get(A+'exported')=='true'
assert access.find('meta-data').get(A+'resource')=='@xml/agent_accessibility'
job=services['.NativeScheduleService']
assert job.get(A+'permission')=='android.permission.BIND_JOB_SERVICE'
assert job.get(A+'exported')=='false'
projection=services['.NativeCaptureService']
assert projection.get(A+'foregroundServiceType')=='mediaProjection'
assert projection.get(A+'exported')=='false'
permissions={n.get(A+'name') for n in root.findall('uses-permission')}
assert 'android.permission.FOREGROUND_SERVICE_MEDIA_PROJECTION' in permissions
assert 'android.permission.RECEIVE_BOOT_COMPLETED' in permissions
assert 'android.permission.ACCESS_BACKGROUND_LOCATION' not in permissions
config=ET.parse('res/xml/agent_accessibility.xml').getroot()
assert config.get(A+'canRetrieveWindowContent')=='true'
assert config.get(A+'canPerformGestures') is None
print('PASS native component contracts: OS-protected accessibility/job services, private projection service/type/permission, no background location or coordinate gestures. Not device activation.')
