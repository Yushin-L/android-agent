"""Test transport to the real Python repository, without network or user state."""
import importlib.util,json,sys
spec=importlib.util.spec_from_file_location('repository_fixture',sys.argv[1]);module=importlib.util.module_from_spec(spec);spec.loader.exec_module(module)
call=json.load(sys.stdin);backend=module.Backend(sys.argv[2])
if call['action']=='fixture_pair':
    code=backend.pair_code()
    print(json.dumps(backend.handle('pair','',{'code':code['code']})))
else:
    try:print(json.dumps(backend.handle(call['action'],call['auth'],call['body'])))
    except module.Error as e:print(json.dumps({'error':e.code}))
backend.db.close()
