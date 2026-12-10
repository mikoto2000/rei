package dev.mikoto2000.rei.richtext;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Pure Bluesky facet extraction shared by replies and fixed autonomous records. */
public final class BlueskyRichText {
  private BlueskyRichText() {}

  /** URL照合規則。 */
  private static final Pattern URL_PATTERN = Pattern.compile("https?://\\S+");

  /** HASHTAG照合規則。 */
  private static final Pattern HASHTAG_PATTERN =
      Pattern.compile("(?<![A-Za-z0-9_])#([\\p{L}\\p{N}_]+)");

  /** 宛先の指定照合規則。 */
  private static final Pattern MENTION_PATTERN =
      Pattern.compile("(?<![A-Za-z0-9_])@([A-Za-z0-9](?:[A-Za-z0-9.-]*[A-Za-z0-9])?)");

  /** 利用先に渡せるよう、FacetsJSON変換を組み立てる。 */
  public static String buildFacetsJson(String text) {
    return buildFacetsJson(text, handle -> null);
  }

  /** 利用先に渡せるよう、FacetsJSON変換を組み立てる。 */
  public static String buildFacetsJson(String text, Function<String, String> mentionResolver) {
    List<Facet> facets = extractFacets(text, mentionResolver);
    if (facets.isEmpty()) {
      return "";
    }
    StringBuilder json = new StringBuilder("[");
    for (int i = 0; i < facets.size(); i++) {
      Facet facet = facets.get(i);
      if (i > 0) {
        json.append(",");
      }
      json.append("{\"index\":{\"byteStart\":")
          .append(facet.byteStart())
          .append(",\"byteEnd\":")
          .append(facet.byteEnd());
      if (facet.type() == FacetType.LINK) {
        json.append("},\"features\":[{\"$type\":\"app.bsky.richtext.facet#link\",\"uri\":\"")
            .append(escapeJsonStatic(facet.value()))
            .append("\"}]}");
      } else if (facet.type() == FacetType.TAG) {
        json.append("},\"features\":[{\"$type\":\"app.bsky.richtext.facet#tag\",\"tag\":\"")
            .append(escapeJsonStatic(facet.value()))
            .append("\"}]}");
      } else {
        json.append("},\"features\":[{\"$type\":\"app.bsky.richtext.facet#mention\",\"did\":\"")
            .append(escapeJsonStatic(facet.value()))
            .append("\"}]}");
      }
    }
    json.append("]");
    return json.toString();
  }

  /** 後続の判断に必要な情報を得るため、Facetsを抽出する。 */
  static List<Facet> extractFacets(String text) {
    return extractFacets(text, handle -> null);
  }

  /** 後続の判断に必要な情報を得るため、Facetsを抽出する。 */
  static List<Facet> extractFacets(String text, Function<String, String> mentionResolver) {
    ArrayList<Facet> facets = new ArrayList<>();
    facets.addAll(
        extractLinkFacets(text).stream()
            .map(f -> new Facet(f.byteStart(), f.byteEnd(), FacetType.LINK, f.uri()))
            .toList());
    facets.addAll(
        extractTagFacets(text).stream()
            .map(f -> new Facet(f.byteStart(), f.byteEnd(), FacetType.TAG, f.tag()))
            .toList());
    facets.addAll(
        extractMentionFacets(text, mentionResolver).stream()
            .map(f -> new Facet(f.byteStart(), f.byteEnd(), FacetType.MENTION, f.did()))
            .toList());
    facets.sort((a, b) -> Integer.compare(a.byteStart(), b.byteStart()));
    return facets;
  }

  /** 後続の判断に必要な情報を得るため、リンクFacetsを抽出する。 */
  public static List<LinkFacet> extractLinkFacets(String text) {
    ArrayList<LinkFacet> facets = new ArrayList<>();
    if (text == null || text.isBlank()) {
      return facets;
    }
    Matcher matcher = URL_PATTERN.matcher(text);
    while (matcher.find()) {
      int start = matcher.start();
      int end = matcher.end();
      String url = text.substring(start, end);
      int trimmedEnd = trimTrailingPunctuation(url);
      if (trimmedEnd <= 0) {
        continue;
      }
      url = url.substring(0, trimmedEnd);
      end = start + trimmedEnd;
      int byteStart = utf8ByteLength(text.substring(0, start));
      int byteEnd = byteStart + utf8ByteLength(text.substring(start, end));
      facets.add(new LinkFacet(byteStart, byteEnd, url));
    }
    return facets;
  }

  /** 後続の判断に必要な情報を得るため、タグFacetsを抽出する。 */
  public static List<TagFacet> extractTagFacets(String text) {
    ArrayList<TagFacet> facets = new ArrayList<>();
    if (text == null || text.isBlank()) {
      return facets;
    }
    Matcher matcher = HASHTAG_PATTERN.matcher(text);
    while (matcher.find()) {
      int start = matcher.start();
      int end = matcher.end();
      int byteStart = utf8ByteLength(text.substring(0, start));
      int byteEnd = byteStart + utf8ByteLength(text.substring(start, end));
      facets.add(new TagFacet(byteStart, byteEnd, matcher.group(1)));
    }
    return facets;
  }

  /** 後続の判断に必要な情報を得るため、宛先の指定Facetsを抽出する。 */
  public static List<MentionFacet> extractMentionFacets(
      String text, Function<String, String> mentionResolver) {
    ArrayList<MentionFacet> facets = new ArrayList<>();
    if (text == null || text.isBlank()) {
      return facets;
    }
    Matcher matcher = MENTION_PATTERN.matcher(text);
    while (matcher.find()) {
      String handle = matcher.group(1);
      String did = mentionResolver.apply(handle);
      if (did == null || did.isBlank()) {
        continue;
      }
      int start = matcher.start();
      int end = matcher.end();
      int byteStart = utf8ByteLength(text.substring(0, start));
      int byteEnd = byteStart + utf8ByteLength(text.substring(start, end));
      facets.add(new MentionFacet(byteStart, byteEnd, handle, did));
    }
    return facets;
  }

  /** Blueskyとの連携で用いる余白の除去TrailingPunctuationを返す。 */
  private static int trimTrailingPunctuation(String url) {
    int end = url.length();
    while (end > 0) {
      char c = url.charAt(end - 1);
      if (c == '.' || c == ',' || c == ';' || c == ':' || c == '!' || c == '?' || c == ')'
          || c == ']') {
        end--;
      } else {
        break;
      }
    }
    return end;
  }

  /** Blueskyとの連携で用いるUTF8バイト長さを返す。 */
  private static int utf8ByteLength(String value) {
    return value.getBytes(StandardCharsets.UTF_8).length;
  }

  /** Blueskyとの連携で用いる特殊文字の保護JSON変換Staticを返す。 */
  private static String escapeJsonStatic(String input) {
    return input
        .replace("\\", "\\\\")
        .replace("\"", "\\\"")
        .replace("\n", "\\n")
        .replace("\r", "\\r");
  }

  /**
   * Blueskyとの連携で受け渡すリンクFacetを表す。
   *
   * @param byteStart バイト開始
   * @param byteEnd バイト終了
   * @param uri 参照先のURI
   */
  public record LinkFacet(int byteStart, int byteEnd, String uri) {}

  /**
   * Blueskyとの連携で受け渡すタグFacetを表す。
   *
   * @param byteStart バイト開始
   * @param byteEnd バイト終了
   * @param tag タグ
   */
  public record TagFacet(int byteStart, int byteEnd, String tag) {}

  /**
   * Blueskyとの連携で受け渡す宛先の指定Facetを表す。
   *
   * @param byteStart バイト開始
   * @param byteEnd バイト終了
   * @param handle 操作対象
   * @param did 分散識別子
   */
  public record MentionFacet(int byteStart, int byteEnd, String handle, String did) {}

  /** Blueskyとの連携におけるFacet種別の選択肢。 */
  private enum FacetType {
    /** リンク。 */
    LINK,
    /** タグ。 */
    TAG,
    /** 宛先の指定。 */
    MENTION
  }

  /**
   * Blueskyとの連携で受け渡すFacetを表す。
   *
   * @param byteStart バイト開始
   * @param byteEnd バイト終了
   * @param type 種別
   * @param value 値
   */
  record Facet(int byteStart, int byteEnd, FacetType type, String value) {}
}
