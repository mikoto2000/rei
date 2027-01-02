export type Diagnostic = {
  path: string;
  message: string;
  line?: number;
  column?: number;
};

type JsonValue = string | number | boolean | null | JsonNode[] | JsonObject;
export type JsonObject = Map<string, JsonNode>;
export type JsonNode = { value: JsonValue; offset: number; end: number };
type Path = readonly (string | number)[];

const maxBytes = 64 * 1024;
const maxDepth = 8;

export function fieldPath(path: string, key: string): string {
  return /^[a-zA-Z_$][a-zA-Z0-9_$]*$/.test(key)
    ? path + "." + key
    : path + "[" + JSON.stringify(key) + "]";
}

class JsonError extends Error {
  constructor(readonly diagnostic: Diagnostic) {
    super(diagnostic.message);
  }
}

class JsonReader {
  private offset = 0;
  private readonly whitespace = /[ \t\r\n]*/y;
  private readonly stringToken =
    /"(?:[^"\\\u0000-\u001f]|\\(?:["\\/bfnrt]|u[0-9a-fA-F]{4}))*"/y;
  private readonly primitiveToken =
    /(?:-?(?:0|[1-9][0-9]*)(?:\.[0-9]+)?(?:[eE][+-]?[0-9]+)?|true|false|null)/y;

  constructor(private readonly source: string) {}

  read(): JsonNode {
    const root = this.readValue([], 1);
    this.skipWhitespace();
    if (this.offset !== this.source.length)
      this.fail([], "JSON 文書の後に余分な文字があります。");
    return root;
  }

  private readValue(path: Path, depth: number): JsonNode {
    this.skipWhitespace();
    const offset = this.offset;
    let value: JsonValue;
    switch (this.source[offset]) {
      case "{":
        this.checkDepth(path, depth);
        value = this.readObject(path, depth);
        break;
      case "[":
        this.checkDepth(path, depth);
        value = this.readArray(path, depth);
        break;
      case '"':
        value = this.readString(path);
        break;
      default: {
        const token = this.match(this.primitiveToken);
        if (!token) this.fail(path, "JSON の値が必要です。");
        value = JSON.parse(token);
      }
    }
    return { value, offset, end: this.offset };
  }

  private readObject(path: Path, depth: number): JsonObject {
    const fields: JsonObject = new Map();
    this.offset++;
    this.skipWhitespace();
    if (this.consume("}")) return fields;

    do {
      this.skipWhitespace();
      const keyOffset = this.offset;
      const key = this.readString(path);
      const memberPath = [...path, key];
      if (fields.has(key))
        this.fail(memberPath, "キーが重複しています。", keyOffset);
      this.skipWhitespace();
      if (!this.consume(":")) this.fail(memberPath, "「:」が必要です。");
      fields.set(key, this.readValue(memberPath, depth + 1));
      this.skipWhitespace();
      if (this.consume("}")) return fields;
    } while (this.consume(","));
    this.fail(path, "「,」または「}」が必要です。");
  }

  private readArray(path: Path, depth: number): JsonNode[] {
    const items: JsonNode[] = [];
    this.offset++;
    this.skipWhitespace();
    if (this.consume("]")) return items;

    do {
      items.push(this.readValue([...path, items.length], depth + 1));
      this.skipWhitespace();
      if (this.consume("]")) return items;
    } while (this.consume(","));
    this.fail(path, "「,」または「]」が必要です。");
  }

  private readString(path: Path): string {
    const offset = this.offset;
    const token = this.match(this.stringToken);
    if (!token) this.fail(path, "有効な JSON 文字列が必要です。");
    const decoded: string = JSON.parse(token);
    // In Unicode mode a valid surrogate pair is a single code point.
    const loneSurrogate = /[\uD800-\uDFFF]/u;
    if (loneSurrogate.test(token) || loneSurrogate.test(decoded))
      this.fail(path, "不正な Unicode サロゲートが含まれています。", offset);
    return decoded;
  }

  private checkDepth(path: Path, depth: number) {
    if (depth > maxDepth)
      this.fail(path, "オブジェクトと配列の入れ子は 8 階層までです。");
  }

  private match(pattern: RegExp): string | undefined {
    pattern.lastIndex = this.offset;
    const token = pattern.exec(this.source)?.[0];
    if (token !== undefined) this.offset += token.length;
    return token;
  }

  private skipWhitespace() {
    this.match(this.whitespace);
  }

  private consume(character: string): boolean {
    if (this.source[this.offset] !== character) return false;
    this.offset++;
    return true;
  }

  private fail(path: Path, message: string, offset = this.offset): never {
    const lines = this.source.slice(0, offset).split(/\r\n|\r|\n/);
    const displayPath = path.reduce<string>(
      (parent, key) =>
        typeof key === "number"
          ? parent + "[" + key + "]"
          : fieldPath(parent, key),
      "$",
    );
    throw new JsonError({
      path: displayPath,
      message,
      line: lines.length,
      column: lines[lines.length - 1].length + 1,
    });
  }
}

export function readStrictJson(source: string): JsonNode | Diagnostic {
  // UTF-8 never uses fewer bytes than the number of UTF-16 code units.
  if (
    source.length > maxBytes ||
    new TextEncoder().encode(source).length > maxBytes
  ) {
    return { path: "$", message: "JSON は UTF-8 で 64 KiB までです。" };
  }
  try {
    return new JsonReader(source).read();
  } catch (error) {
    if (error instanceof JsonError) return error.diagnostic;
    throw error;
  }
}
