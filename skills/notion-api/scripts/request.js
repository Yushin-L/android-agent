// Rhino function body for agent.code/run_skill. One app-owned HTTP request, no secret access.
var credential = input.credential === undefined ? 'notion.personal' : input.credential;
function fail(code) { throw new Error(code); }
function object(value) { return value !== null && typeof value === 'object' && !Array.isArray(value); }
function keys(value, allowed) {
    Object.keys(value).forEach(function (key) { if (allowed.indexOf(key) < 0) fail('UNSUPPORTED_FIELD_' + key); });
}
function uuid(value) {
    if (typeof value !== 'string' || !/^(?:[0-9a-f]{32}|[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12})$/i.test(value)) fail('NOTION_ID_REQUIRED');
    return value.replace(/-/g, '').toLowerCase().replace(/^(.{8})(.{4})(.{4})(.{4})(.{12})$/, '$1-$2-$3-$4-$5');
}
function size(value) {
    if (value === undefined) return 10;
    if (typeof value !== 'number' || value % 1 !== 0 || value < 1 || value > 100) fail('INVALID_PAGE_SIZE');
    return value;
}
function cursor(value) {
    if (value === undefined) return '';
    if (typeof value !== 'string' || !value || value.length > 2048) fail('INVALID_CURSOR');
    return value;
}
var method = 'GET', path, body, readOnly = true;
try {
    if (typeof credential !== 'string' || !/^(?:shared:)?[a-z][a-z0-9._-]{0,63}$/.test(credential)) fail('INVALID_CREDENTIAL_REFERENCE');
    keys(input, ['op', 'credential', 'id', 'body', 'page_size', 'start_cursor']);
    if (input.body !== undefined && !object(input.body)) fail('BODY_OBJECT_REQUIRED');
    var op = input.op, needsID = ['page','markdown','block','children','database','data_source','query','update_page','append_blocks'].indexOf(op) >= 0;
    var id = needsID ? uuid(input.id) : '';
    if (!needsID && input.id !== undefined) fail('UNEXPECTED_ID');
    if (op !== 'children' && (input.page_size !== undefined || input.start_cursor !== undefined)) fail('PAGINATION_BELONGS_IN_BODY');
    if (['search','query','create_page','update_page','append_blocks'].indexOf(op) < 0 && input.body !== undefined) fail('UNEXPECTED_BODY');
    switch (op) {
    case 'whoami': path = '/users/me'; break;
    case 'page': path = '/pages/' + id; break;
    case 'markdown': path = '/pages/' + id + '/markdown'; break;
    case 'block': path = '/blocks/' + id; break;
    case 'children':
        path = '/blocks/' + id + '/children?page_size=' + size(input.page_size);
        var next = cursor(input.start_cursor); if (next) path += '&start_cursor=' + encodeURIComponent(next);
        break;
    case 'database': path = '/databases/' + id; break;
    case 'data_source': path = '/data_sources/' + id; break;
    case 'search': case 'query':
        method = 'POST'; path = op === 'search' ? '/search' : '/data_sources/' + id + '/query';
        body = input.body || {};
        keys(body, op === 'search' ? ['query','filter','sort','page_size','start_cursor'] : ['filter','sorts','page_size','start_cursor']);
        body.page_size = size(body.page_size); if (body.start_cursor !== undefined) cursor(body.start_cursor);
        break;
    case 'create_page':
        method = 'POST'; path = '/pages'; readOnly = false; body = input.body;
        if (!object(body)) fail('BODY_REQUIRED');
        keys(body, ['parent','properties','children','markdown','icon','cover']);
        if (!object(body.parent) || !object(body.properties)) fail('EXPLICIT_PARENT_AND_PROPERTIES_REQUIRED');
        var parent = body.parent;
        keys(parent, ['type','page_id','data_source_id','workspace']);
        var destinations = ['page_id','data_source_id','workspace'].filter(function(k) { return parent[k] !== undefined; });
        if (destinations.length !== 1) fail('EXACTLY_ONE_PARENT_REQUIRED');
        var parentType = destinations[0];
        if (parent.type !== undefined && parent.type !== parentType) fail('PARENT_TYPE_MISMATCH');
        if (parentType === 'workspace') { if (parent.workspace !== true) fail('INVALID_WORKSPACE_PARENT'); }
        else parent[parentType] = uuid(parent[parentType]);
        if (body.markdown !== undefined && typeof body.markdown !== 'string') fail('MARKDOWN_STRING_REQUIRED');
        if (body.markdown !== undefined && body.children !== undefined) fail('CHOOSE_MARKDOWN_OR_CHILDREN');
        break;
    case 'update_page':
        method = 'PATCH'; path = '/pages/' + id; readOnly = false; body = input.body;
        if (!object(body) || !Object.keys(body).length) fail('BODY_REQUIRED');
        keys(body, ['properties','icon','cover','in_trash']);
        if (body.properties !== undefined && !object(body.properties)) fail('PROPERTIES_OBJECT_REQUIRED');
        if (body.in_trash !== undefined && typeof body.in_trash !== 'boolean') fail('IN_TRASH_BOOLEAN_REQUIRED');
        break;
    case 'append_blocks':
        method = 'PATCH'; path = '/blocks/' + id + '/children'; readOnly = false; body = input.body;
        if (!object(body) || !Array.isArray(body.children) || !body.children.length) fail('CHILDREN_REQUIRED');
        keys(body, ['children','position']);
        break;
    default: fail('UNSUPPORTED_OPERATION');
    }
    if (body && body.children !== undefined && (!Array.isArray(body.children) || body.children.length > 100)) fail('CHILDREN_LIMIT');
    // Leave room for JSON/UTF-8 overhead under the app's 64 KiB transport budget.
    if (body && unescape(encodeURIComponent(JSON.stringify(body))).length > 60000) fail('BODY_TOO_LARGE_SPLIT_OPERATION');
} catch (error) {
    return {ok:false, status:'invalid_input', error:String(error.message), requestSent:false};
}
var request = {url:'https://api.notion.com/v1' + path, method:method, credential:credential,
    headers:{'Notion-Version':'2026-03-11', 'Content-Type':'application/json'}};
if (body !== undefined) request.body = JSON.stringify(body);
var result = device.call('network.http', 'request', request);
if (!result.response) return {ok:false, status:result.status, requestId:result.requestId || null,
    readOnly:readOnly, receipt:result.receipt || null, message:result.message || null};
var response = result.response, data;
try { data = JSON.parse(response.body); if (!object(data)) throw new Error('NOTION_OBJECT_REQUIRED'); }
catch (invalidJSON) { return {ok:false, status:'invalid_response', httpStatus:response.httpStatus,
    requestId:result.requestId, readOnly:readOnly}; }
var success = response.httpStatus >= 200 && response.httpStatus < 300 && data.object !== 'error';
var output = {ok:success, status:response.httpStatus === 202 ? 'accepted' : success ? 'http_success' : 'api_error',
    httpStatus:response.httpStatus, requestId:result.requestId, readOnly:readOnly, semanticVerification:false, data:data};
if (JSON.stringify(output).length > 60000) return {ok:false, status:'response_too_large', httpStatus:response.httpStatus,
    requestId:result.requestId, readOnly:readOnly, objectId:data.id || null,
    message:readOnly ? 'Read smaller block pages; this is not a complete result.' : 'Do not repeat the write. Read the returned object ID or inspect target state.'};
return output;
