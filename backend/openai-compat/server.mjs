import http from 'node:http';

const PORT = Number(process.env.PORT || 8787);
const API_KEY = process.env.GEMINI_API_KEY;
const MODEL = process.env.GEMINI_MODEL || 'gemini-2.5-flash';

function json(res, status, body) {
  res.writeHead(status, {'content-type':'application/json; charset=utf-8'});
  res.end(JSON.stringify(body));
}

export function toGeminiRequest(body) {
  if (!body || !Array.isArray(body.messages) || body.messages.length === 0)
    throw Object.assign(new Error('messages must be a non-empty array'), {status:400});
  const system = body.messages.filter(m => m.role === 'system' || m.role === 'developer')
    .map(m => String(m.content ?? '')).join('\\n');
  const contents = body.messages.filter(m => m.role === 'user' || m.role === 'assistant')
    .map(m => ({role:m.role === 'assistant' ? 'model' : 'user', parts:[{text:String(m.content ?? '')}]}));
  if (!contents.length) throw Object.assign(new Error('At least one user or assistant message is required'), {status:400});
  return {
    ...(system ? {systemInstruction:{parts:[{text:system}]}} : {}),
    contents,
    generationConfig:{...(Number.isFinite(body.temperature) ? {temperature:body.temperature} : {}),
      ...(Number.isInteger(body.max_tokens) ? {maxOutputTokens:body.max_tokens} : {})}
  };
}

export function fromGeminiResponse(data, model = MODEL) {
  const text = (data?.candidates?.[0]?.content?.parts ?? []).map(p => p.text ?? '').join('');
  return {id:'chatcmpl-birdfall', object:'chat.completion', created:Math.floor(Date.now()/1000), model,
    choices:[{index:0, message:{role:'assistant',content:text}, finish_reason:'stop'}],
    usage:{prompt_tokens:0, completion_tokens:0, total_tokens:0}};
}

export function createServer({apiKey = API_KEY, model = MODEL, fetchImpl = fetch} = {}) {
  return http.createServer(async (req, res) => {
    if (req.method === 'GET' && req.url === '/health') return json(res, 200, {ok:true, provider:'gemini', mode:'openai-chat-completions-compat'});
    if (req.method !== 'POST' || req.url !== '/v1/chat/completions') return json(res, 404, {error:{message:'Not found',type:'not_found_error'}});
    if (!apiKey) return json(res, 503, {error:{message:'Server Gemini credential is not configured',type:'configuration_error'}});
    try {
      let raw = '';
      for await (const chunk of req) { raw += chunk; if (raw.length > 1_000_000) throw Object.assign(new Error('Request too large'), {status:413}); }
      const body = JSON.parse(raw);
      const payload = toGeminiRequest(body);
      const upstream = await fetchImpl(`https://generativelanguage.googleapis.com/v1beta/models/${encodeURIComponent(model)}:generateContent`, {
        method:'POST', headers:{'content-type':'application/json','x-goog-api-key':apiKey}, body:JSON.stringify(payload)});
      const data = await upstream.json();
      if (!upstream.ok) return json(res, upstream.status, {error:{message:data?.error?.message ?? 'Gemini request failed',type:'provider_error'}});
      return json(res, 200, fromGeminiResponse(data, model));
    } catch (error) {
      return json(res, error.status || 400, {error:{message:error.status ? error.message : 'Invalid request or upstream response',type:'invalid_request_error'}});
    }
  });
}

if (process.argv[1] && new URL(import.meta.url).pathname === process.argv[1]) {
  createServer().listen(PORT, '0.0.0.0', () => console.log(`Birdfall compatibility adapter listening on ${PORT}`));
}
