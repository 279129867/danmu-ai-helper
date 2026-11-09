package com.danmu.aihelper;

import android.content.Context;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.Charset;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CodingErrorAction;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

/**
 * 本地知识库：关键词命中就直接念原文，不经模型。
 * 价格、链接、条件这类硬信息必须走这里 —— 让模型改写数字是必然会犯的错。
 *
 * 文件格式（每行一条，| 分隔，左边关键词可用 , ， / 、 分隔多个）：
 *   多少钱,什么价,几块|三十九块九，一号链接
 *   发货,多久发|48 小时内，佛山仓直发
 * 以 # 开头的行是注释。
 */
public class KnowledgeBase {

    public static final String FILE_NAME = "knowledge.txt";

    /** 一条弹幕最多取几条片段去融合（多了模型连不顺畅，也念太久） */
    private static final int MAX_FRAGMENTS = 4;

    private static class Entry {
        final String kw;
        final String answer;

        Entry(String kw, String answer) {
            this.kw = kw;
            this.answer = answer;
        }
    }

    private final List<Entry> entries = new ArrayList<>();
    private String error = "";

    public static File fileFor(Context ctx) {
        return new File(ctx.getFilesDir(), FILE_NAME);
    }

    /** 记事本默认存 ANSI(GBK)，先按 UTF-8 严解码，失败再回退 GBK，避免满屏乱码 */
    private static String decode(byte[] bytes) {
        int start = 0;
        if (bytes.length >= 3 && (bytes[0] & 0xFF) == 0xEF
                && (bytes[1] & 0xFF) == 0xBB && (bytes[2] & 0xFF) == 0xBF) {
            start = 3;
        }
        try {
            CharsetDecoder d = Charset.forName("UTF-8").newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT);
            return d.decode(ByteBuffer.wrap(bytes, start, bytes.length - start)).toString();
        } catch (Exception e) {
            try {
                return new String(bytes, start, bytes.length - start, "GBK");
            } catch (Exception e2) {
                return new String(bytes, start, bytes.length - start);
            }
        }
    }

    public boolean load(Context ctx) {
        entries.clear();
        error = "";
        File f = fileFor(ctx);
        if (!f.exists()) {
            return false;
        }
        try {
            byte[] data = readAll(f);
            String text = decode(data);
            if (text.startsWith("\uFEFF")) {
                text = text.substring(1);
            }
            for (String raw : text.split("\r\n|\n|\r")) {
                String line = raw.trim();
                if (line.isEmpty() || line.startsWith("#")) {
                    continue;
                }
                int bar = line.indexOf('|');
                if (bar <= 0) {
                    bar = line.indexOf('｜');
                }
                if (bar <= 0) {
                    continue;
                }
                String left = line.substring(0, bar).trim();
                String answer = line.substring(bar + 1).trim();
                if (answer.isEmpty()) {
                    continue;
                }
                for (String k : left.split("[,，/、]")) {
                    String kw = k.trim().toLowerCase();
                    if (!kw.isEmpty()) {
                        entries.add(new Entry(kw, answer));
                    }
                }
            }
        } catch (Exception e) {
            error = e.getMessage() == null ? e.toString() : e.getMessage();
            return false;
        }
        // 长关键词优先：否则"多少钱"会被"钱"抢先命中，答错话
        Collections.sort(entries, new Comparator<Entry>() {
            @Override
            public int compare(Entry a, Entry b) {
                return b.kw.length() - a.kw.length();
            }
        });
        return !entries.isEmpty();
    }

    private static byte[] readAll(File f) throws IOException {
        java.io.FileInputStream in = new java.io.FileInputStream(f);
        try {
            byte[] buf = new byte[(int) f.length()];
            int off = 0;
            int n;
            while (off < buf.length && (n = in.read(buf, off, buf.length - off)) > 0) {
                off += n;
            }
            if (off == buf.length) {
                return buf;
            }
            byte[] small = new byte[off];
            System.arraycopy(buf, 0, small, 0, off);
            return small;
        } finally {
            in.close();
        }
    }

    /** 命中就返回库里那句原文，没命中返回 null（交给模型） */
    public String match(String danmu) {
        if (danmu == null || danmu.trim().isEmpty() || entries.isEmpty()) {
            return null;
        }
        String t = danmu.toLowerCase();
        for (Entry e : entries) {
            if (t.contains(e.kw)) {
                return e.answer;
            }
        }
        return null;
    }

    /** 一条弹幕命中的所有片段（去重、按长关键词优先、最多 MAX_FRAGMENTS 条） */
    public List<String> matchFragments(String danmu) {
        ArrayList<String> out = new ArrayList<>();
        if (danmu == null || danmu.trim().isEmpty() || entries.isEmpty()) {
            return out;
        }
        String t = danmu.toLowerCase();
        for (Entry e : entries) {
            if (!t.contains(e.kw)) {
                continue;
            }
            boolean dup = false;
            for (String a : out) {
                if (a.equals(e.answer) || a.contains(e.answer) || e.answer.contains(a)) {
                    dup = true;
                    break;
                }
            }
            if (dup) {
                continue;
            }
            out.add(e.answer);
            if (out.size() >= MAX_FRAGMENTS) {
                break;
            }
        }
        return out;
    }

    public int size() {
        return entries.size();
    }

    public String error() {
        return error;
    }

    /** 从外部输入流整体写入知识库文件（导入用） */
    public static void writeFrom(Context ctx, java.io.InputStream in) throws IOException {
        FileOutputStream out = new FileOutputStream(fileFor(ctx));
        try {
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
            }
            out.flush();
        } finally {
            out.close();
        }
    }
}
