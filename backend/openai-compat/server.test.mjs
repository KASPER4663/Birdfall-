import {test} from 'node:test';
import assert from 'node:assert/strict';
import {toGeminiRequest, fromGeminiResponse, createServer} from './server.mjs';

test('maps OpenAI-style roles and system instruction into Gemini format', () => {
  const got = toGeminiRequest({messages:[{role:'system',content:'Be concise'},{role:'user',content:'Hi'},{role:'assistant',content:'Hello'},{role:'user',content:'Again'}],temperature:0.2,max_tokens:80});
  assert.deepEqual(got.systemInstruction,{parts:[{text:'Be concise'}]});
  assert.deepEqual(got.contents.map(x=>x.role),['user','model','user']);
  assert.equal(got.generationConfig.maxOutputTokens,80);
});

test('converts Gemini candidate text to OpenAI-style completion response', () => {
  const got = fromGeminiResponse({candidates:[{content:{parts:[{text:'Hello '},{text:'Birdfall'}]}}]},'gemini-test');
  assert.equal(got.object,'chat.completion');
  assert.equal(got.model,'gemini-test');
  assert.equal(got.choices[0].message.content,'Hello Birdfall');
});

test('rejects missing messages', () => assert.throws(() => toGeminiRequest({messages:[]}), /messages/));

test('HTTP endpoint forwards to Gemini and returns compatible JSON', async t => {
  let captured;
  const server = createServer({apiKey:'test-only',model:'gemini-test',fetchImpl:async (url, options) => {
    captured = {url, options};
    return {ok:true,status:200,json:async()=>({candidates:[{content:{parts:[{text:'Adapter works'}]}}]})};
  }});
  await new Promise(resolve=>server.listen(0,'127.0.0.1',resolve));
  t.after(()=>server.close());
  const address = server.address();
  const response = await fetch(`http://127.0.0.1:${address.port}/v1/chat/completions`, {method:'POST',headers:{'content-type':'application/json'},body:JSON.stringify({model:'gpt-4o',messages:[{role:'user',content:'test'}]})});
  const data = await response.json();
  assert.equal(response.status,200);
  assert.equal(data.choices[0].message.content,'Adapter works');
  assert.match(captured.url,/gemini-test:generateContent/);
  assert.equal(captured.options.headers['x-goog-api-key'],'test-only');
});
