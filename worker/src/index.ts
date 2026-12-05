/**
 * 韓国語ヘルパー 単語解説API（Cloudflare Workers AI 無料枠で動作）
 *
 * POST /explain
 *   Header: Authorization: Bearer <APP_TOKEN>
 *   Body:   { "text": "日本語の文", "politeness": "haeyo" | "hamnida" | "banmal" }
 *   200:    { korean, grammar, words: [{ ko, reading, meaning, pos, base, note }] }
 *   429:    { error: "quota" }  … 1日の無料枠（10,000 Neurons）を使い切った
 */

export interface Env {
  AI: Ai;
  APP_TOKEN: string;
  MODEL?: string;
}

type Politeness = "haeyo" | "hamnida" | "banmal";

// 上から順に試す（Gemma 4 → Llama 3.3 70B → Qwen3）
const DEFAULT_MODELS =
  "@cf/google/gemma-4-26b-a4b-it,@cf/meta/llama-3.3-70b-instruct-fp8-fast,@cf/qwen/qwen3-30b-a3b-fp8";
const MAX_INPUT_CHARS = 500;
const MAX_WORDS = 30;

const POLITENESS_RULE: Record<Politeness, string> = {
  haeyo: "해요체（〜요で終わる、やわらかい丁寧語）",
  hamnida: "합니다체（〜ㅂ니다/습니다で終わる、かしこまった丁寧語）",
  banmal: "반말（友達同士のタメ口）",
};

interface Word {
  ko: string;
  reading: string;
  meaning: string;
  pos: string;
  base: string;
  note: string;
}

interface Explanation {
  korean: string;
  grammar: string;
  words: Word[];
}

export default {
  async fetch(request: Request, env: Env): Promise<Response> {
    const url = new URL(request.url);

    if (request.method === "GET" && url.pathname === "/") {
      return json({ ok: true, service: "ko-helper-api" });
    }
    if (request.method !== "POST" || url.pathname !== "/explain") {
      return json({ error: "not_found" }, 404);
    }

    // 合言葉チェック（他人に無料枠を使われないように）
    if (!env.APP_TOKEN || request.headers.get("Authorization") !== `Bearer ${env.APP_TOKEN}`) {
      return json({ error: "unauthorized" }, 401);
    }

    let body: { text?: unknown; politeness?: unknown };
    try {
      body = await request.json();
    } catch {
      return json({ error: "bad_json" }, 400);
    }

    const text = String(body.text ?? "").trim().slice(0, MAX_INPUT_CHARS);
    if (!text) return json({ error: "empty" }, 400);

    const politeness: Politeness =
      body.politeness === "hamnida" || body.politeness === "banmal" ? body.politeness : "haeyo";

    // MODEL はカンマ区切りで複数書ける。先頭から試して、使えないモデルなら次へ
    const models = (env.MODEL || DEFAULT_MODELS).split(",").map((m) => m.trim()).filter(Boolean);
    const messages = buildMessages(text, politeness);

    for (const model of models) {
      try {
        const out = await (env.AI as unknown as { run: (m: string, i: unknown) => Promise<unknown> }).run(
          model,
          buildInput(model, messages),
        );
        const parsed = extractJson(extractText(out));
        if (!parsed) {
          console.warn("parse_failed", model);
          continue;
        }
        const result = normalize(parsed);
        if (!result.korean) {
          console.warn("empty_korean", model);
          continue;
        }
        return json(result);
      } catch (e) {
        const message = e instanceof Error ? e.message : String(e);
        // 無料枠切れ（例: "4006: you have used up your daily free allocation of 10,000 neurons"）
        if (/4006|free allocation|neurons/i.test(message)) {
          return json({ error: "quota" }, 429);
        }
        console.error("AI error", model, message);
      }
    }
    return json({ error: "ai_failed" }, 502);
  },
} satisfies ExportedHandler<Env>;

type ChatMessage = { role: string; content: string };

/** モデルごとの入力。考える（reasoning）モードがあるモデルは切って、返事を速く・安くする */
function buildInput(model: string, messages: ChatMessage[]) {
  const input: Record<string, unknown> = { messages, max_tokens: 1500, temperature: 0.2 };
  if (/gemma-4|qwen3/i.test(model)) {
    input.chat_template_kwargs = { enable_thinking: false };
  }
  return input;
}

/** モデルの返事からテキストを取り出す（従来の response 形式と OpenAI 形式の両方に対応） */
function extractText(out: unknown): string {
  const o = (out ?? {}) as Record<string, any>;
  let text: unknown = o.response;
  if (text == null && Array.isArray(o.choices)) text = o.choices[0]?.message?.content ?? o.choices[0]?.text;
  if (text == null && o.result) text = o.result.response;
  if (typeof text !== "string") text = text == null ? "" : JSON.stringify(text);
  // 考えた過程（<think>…</think>）が混ざっていたら取り除く
  return (text as string).replace(/<think>[\s\S]*?<\/think>/gi, "");
}

function buildMessages(text: string, politeness: Politeness): ChatMessage[] {
  const system = [
    "あなたは日本人に韓国語を教える先生です。",
    `ユーザーの日本語を自然な韓国語に翻訳してください。文体は必ず ${POLITENESS_RULE[politeness]} にします。`,
    "そのうえで、翻訳した韓国語を単語（助詞・語尾も意味のある単位で）に分けて、日本語で解説します。",
    "出力は次の形のJSONだけにしてください。説明文やコードブロックは付けないでください。",
    "{",
    '  "korean": "翻訳した韓国語の文",',
    '  "grammar": "文全体の文法や言い回しのポイント（日本語で1〜2文）",',
    '  "words": [',
    '    {"ko": "韓国語の単語（文中の形）", "reading": "カタカナの読み", "meaning": "日本語の意味",',
    '     "pos": "品詞（名詞・動詞・形容詞・助詞・語尾など）", "base": "辞書に載っている原形（同じなら空文字）",',
    '     "note": "活用・使い方の短いメモ（なければ空文字）"}',
    "  ]",
    "}",
    "words は文中の出現順に並べてください。",
  ].join("\n");

  return [
    { role: "system", content: system },
    { role: "user", content: text },
  ];
}

/** モデルの出力からJSON部分を取り出す（```json で囲まれていても対応） */
function extractJson(raw: string): unknown | null {
  const cleaned = raw.replace(/```(?:json)?/gi, "").trim();
  const start = cleaned.indexOf("{");
  const end = cleaned.lastIndexOf("}");
  if (start < 0 || end <= start) return null;
  try {
    return JSON.parse(cleaned.slice(start, end + 1));
  } catch {
    return null;
  }
}

function str(v: unknown): string {
  return typeof v === "string" ? v.trim() : v == null ? "" : String(v).trim();
}

function normalize(input: unknown): Explanation {
  const o = (input ?? {}) as Record<string, unknown>;
  const words = Array.isArray(o.words) ? o.words : [];
  return {
    korean: str(o.korean),
    grammar: str(o.grammar),
    words: words.slice(0, MAX_WORDS).map((w) => {
      const x = (w ?? {}) as Record<string, unknown>;
      return {
        ko: str(x.ko),
        reading: str(x.reading),
        meaning: str(x.meaning),
        pos: str(x.pos),
        base: str(x.base),
        note: str(x.note),
      };
    }).filter((w) => w.ko),
  };
}

function json(data: unknown, status = 200): Response {
  return new Response(JSON.stringify(data), {
    status,
    headers: { "Content-Type": "application/json; charset=utf-8" },
  });
}
