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

const DEFAULT_MODEL = "@cf/google/gemma-3-12b-it";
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

    const model = env.MODEL || DEFAULT_MODEL;

    try {
      // モデル名は設定で差し替えられるようにしているので、型は緩めて呼ぶ
      const out = (await (env.AI as unknown as { run: (m: string, i: unknown) => Promise<unknown> }).run(model, {
        messages: buildMessages(text, politeness),
        max_tokens: 1200,
        temperature: 0.2,
      })) as { response?: unknown };

      const raw =
        typeof out?.response === "string" ? out.response : JSON.stringify(out?.response ?? "");
      const parsed = extractJson(raw);
      if (!parsed) return json({ error: "parse_failed" }, 502);

      return json(normalize(parsed));
    } catch (e) {
      const message = e instanceof Error ? e.message : String(e);
      // 無料枠切れ（例: "4006: you have used up your daily free allocation of 10,000 neurons"）
      if (/4006|free allocation|neurons/i.test(message)) {
        return json({ error: "quota" }, 429);
      }
      console.error("AI error", message);
      return json({ error: "ai_failed" }, 502);
    }
  },
} satisfies ExportedHandler<Env>;

function buildMessages(text: string, politeness: Politeness) {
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
