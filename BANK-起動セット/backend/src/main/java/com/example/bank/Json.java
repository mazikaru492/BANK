package com.example.bank;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.*;

/** Dependency-free JSON codec. Strings must contain valid Unicode scalar values. */
final class Json {
    private static final int MAX_DEPTH = 128;
    private Json() {}

    static Object parse(String source) {
        Parser p = new Parser(Objects.requireNonNull(source));
        Object value = p.value(0);
        p.space();
        if (p.at != source.length()) throw p.error("Trailing input");
        return value;
    }

    static String stringify(Object value) {
        StringBuilder out = new StringBuilder();
        write(value,out,0);
        return out.toString();
    }

    /** Human-readable file format; API responses continue using compact JSON. */
    static String stringifyPretty(Object value) {
        StringBuilder out=new StringBuilder();
        writePretty(value,out,0);
        return out.toString();
    }

    private static void writePretty(Object value,StringBuilder out,int depth) {
        if(depth>MAX_DEPTH) throw new IllegalArgumentException("JSON nesting limit exceeded");
        if(value instanceof Map<?,?> map) {
            out.append('{'); boolean comma=false;
            for(var entry:map.entrySet()) {
                if(!(entry.getKey() instanceof String key)) throw new IllegalArgumentException("Expected string key");
                if(comma) out.append(','); comma=true;
                out.append('\n').append("  ".repeat(depth+1)); quote(key,out); out.append(": ");
                writePretty(entry.getValue(),out,depth+1);
            }
            if(comma) out.append('\n').append("  ".repeat(depth));
            out.append('}');
        } else if(value instanceof List<?> list) {
            out.append('['); boolean comma=false;
            for(Object item:list) {
                if(comma) out.append(','); comma=true;
                out.append('\n').append("  ".repeat(depth+1)); writePretty(item,out,depth+1);
            }
            if(comma) out.append('\n').append("  ".repeat(depth));
            out.append(']');
        } else { write(value,out,depth); }
    }

    @SuppressWarnings("unchecked")
    static Map<String,Object> object(Object value) {
        if (!(value instanceof Map<?,?> map)) throw new IllegalArgumentException("Expected JSON object");
        for (Object key : map.keySet()) if (!(key instanceof String)) throw new IllegalArgumentException("Expected string key");
        return (Map<String,Object>) map;
    }

    @SuppressWarnings("unchecked")
    static List<Object> array(Object value) {
        if (!(value instanceof List<?>)) throw new IllegalArgumentException("Expected JSON array");
        return (List<Object>) value;
    }

    private static void write(Object value,StringBuilder out,int depth) {
        if (depth > MAX_DEPTH) throw new IllegalArgumentException("JSON nesting limit exceeded");
        if (value == null) { out.append("null"); return; }
        if (value instanceof String s) { quote(s,out); return; }
        if (value instanceof Boolean) { out.append(value); return; }
        if (value instanceof Number n) {
            if (!(n instanceof Byte || n instanceof Short || n instanceof Integer || n instanceof Long || n instanceof BigInteger || n instanceof BigDecimal || n instanceof Double || n instanceof Float)) throw new IllegalArgumentException("Unsupported number");
            if ((n instanceof Double d && !Double.isFinite(d)) || (n instanceof Float f && !Float.isFinite(f))) throw new IllegalArgumentException("Nonfinite number");
            out.append(n); return;
        }
        if (value instanceof Map<?,?> map) {
            out.append('{'); boolean comma = false;
            for (Map.Entry<?,?> e : map.entrySet()) {
                if (!(e.getKey() instanceof String key)) throw new IllegalArgumentException("Expected string key");
                if (comma) out.append(','); comma = true;
                quote(key,out); out.append(':'); write(e.getValue(),out,depth+1);
            }
            out.append('}'); return;
        }
        if (value instanceof List<?> list) {
            out.append('['); boolean comma = false;
            for (Object item : list) { if (comma) out.append(','); comma = true; write(item,out,depth+1); }
            out.append(']'); return;
        }
        throw new IllegalArgumentException("Unsupported JSON value");
    }

    private static void validUnicode(String s) {
        for (int i=0;i<s.length();i++) {
            char c=s.charAt(i);
            if (Character.isHighSurrogate(c)) {
                if (++i>=s.length() || !Character.isLowSurrogate(s.charAt(i))) throw new IllegalArgumentException("Invalid Unicode surrogate");
            } else if (Character.isLowSurrogate(c)) throw new IllegalArgumentException("Invalid Unicode surrogate");
        }
    }

    private static void quote(String s,StringBuilder out) {
        validUnicode(s); out.append('"');
        for(int i=0;i<s.length();i++) {
            char c=s.charAt(i);
            switch(c) {
                case '"' -> out.append("\\\"");
                case '\\' -> out.append("\\\\");
                case '\b' -> out.append("\\b");
                case '\f' -> out.append("\\f");
                case '\n' -> out.append("\\n");
                case '\r' -> out.append("\\r");
                case '\t' -> out.append("\\t");
                default -> { if(c<0x20) { out.append("\\u"); String hex=Integer.toHexString(c); out.append("0".repeat(4-hex.length())).append(hex); } else out.append(c); }
            }
        }
        out.append('"');
    }

    private static final class Parser {
        final String source; int at;
        Parser(String source) { this.source=source; }
        IllegalArgumentException error(String message) { return new IllegalArgumentException(message + " at " + at); }
        void space() { while(at<source.length() && " \r\n\t".indexOf(source.charAt(at))>=0) at++; }
        boolean take(char c) { if(at<source.length() && source.charAt(at)==c) { at++; return true; } return false; }
        Object value(int depth) {
            if(depth>MAX_DEPTH) throw error("JSON nesting limit exceeded");
            space(); if(at>=source.length()) throw error("Expected value");
            char c=source.charAt(at);
            if(c=='"') return string();
            if(c=='{') {
                at++; Map<String,Object> map=new LinkedHashMap<>(); space(); if(take('}')) return map;
                do {
                    space(); if(at>=source.length() || source.charAt(at)!='"') throw error("Expected object key");
                    String key=string(); space(); if(!take(':')) throw error("Expected colon");
                    if(map.containsKey(key)) throw error("Duplicate key");
                    map.put(key,value(depth+1)); space(); if(take('}')) return map;
                } while(take(','));
                throw error("Expected comma or object end");
            }
            if(c=='[') {
                at++; List<Object> list=new ArrayList<>(); space(); if(take(']')) return list;
                do { list.add(value(depth+1)); space(); if(take(']')) return list; } while(take(','));
                throw error("Expected comma or array end");
            }
            for(String literal : List.of("true","false","null")) {
                if(source.startsWith(literal,at)) { at+=literal.length(); return literal.equals("null") ? null : Boolean.valueOf(literal); }
            }
            return number();
        }
        String string() {
            at++; StringBuilder result=new StringBuilder();
            while(at<source.length()) {
                char c=source.charAt(at++);
                if(c=='"') { String value=result.toString(); validUnicode(value); return value; }
                if(c<0x20) throw error("Control character in string");
                if(c!='\\') { result.append(c); continue; }
                if(at>=source.length()) throw error("Incomplete escape");
                char escape=source.charAt(at++);
                switch(escape) {
                    case '"','\\','/' -> result.append(escape);
                    case 'b' -> result.append('\b');
                    case 'f' -> result.append('\f');
                    case 'n' -> result.append('\n');
                    case 'r' -> result.append('\r');
                    case 't' -> result.append('\t');
                    case 'u' -> {
                        if(at+4>source.length()) throw error("Incomplete unicode escape");
                        int code=0;
                        for(int i=0;i<4;i++) { char digit=source.charAt(at++); int n=digit>='0'&&digit<='9'?digit-'0':digit>='a'&&digit<='f'?digit-'a'+10:digit>='A'&&digit<='F'?digit-'A'+10:-1; if(n<0) throw error("Invalid unicode escape"); code=(code<<4)|n; }
                        result.append((char)code);
                    }
                    default -> throw error("Invalid escape");
                }
            }
            throw error("Unterminated string");
        }
        boolean digit() { return at<source.length() && source.charAt(at)>='0' && source.charAt(at)<='9'; }
        Object number() {
            int start=at; take('-');
            if(take('0')) { if(digit()) throw error("Leading zero"); }
            else { if(!digit()) throw error("Expected number"); while(digit()) at++; }
            boolean decimal=false;
            if(take('.')) { decimal=true; if(!digit()) throw error("Expected fraction"); while(digit()) at++; }
            if(take('e') || take('E')) { decimal=true; if(!take('+')) take('-'); if(!digit()) throw error("Expected exponent"); while(digit()) at++; }
            String text=source.substring(start,at);
            try { if(!decimal) { try { return Long.valueOf(text); } catch(NumberFormatException overflow) { return new BigDecimal(text); } } return new BigDecimal(text); }
            catch(NumberFormatException ex) { throw error("Invalid number"); }
        }
    }
}
