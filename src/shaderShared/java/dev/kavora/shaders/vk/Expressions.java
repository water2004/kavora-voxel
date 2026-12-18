package dev.kavora.shaders.vk;

import java.util.HashMap;
import java.util.Map;
import java.util.function.DoubleBinaryOperator;
import java.util.function.DoubleUnaryOperator;

/** Scalar graph expressions. Names bind once, reads during frame recording allocate nothing.
 * No Java reflection, script engine, file access, or unbounded control flow. */
public final class Expressions {
    @FunctionalInterface public interface Value {
        double get();
        default boolean test() { return get() != 0; }
        default int size() {
            double n = Math.ceil(get());
            if (!(n >= 1 && n <= Integer.MAX_VALUE)) throw new IllegalArgumentException("Invalid extent " + n);
            return (int)n;
        }
    }

    private static final class Slot implements Value {
        double value;
        public double get() { return value; }
    }
    private final Map<String,Slot> slots = new HashMap<>();

    public void declare(String name) { declare(name,false); }
    void declarePrevious(String name) { declare(name,true); }
    private void declare(String name,boolean previous) {
        if (!name.matches("[A-Za-z_][A-Za-z0-9_]*") || slots.putIfAbsent(previous?"prev."+name:name,new Slot()) != null)
            throw new IllegalArgumentException("Invalid or duplicate variable " + name);
    }
    // Resolve references between definitions in the same phase without relying
    // on JSON object order. The parser still binds reads to slots just once.
    private java.util.function.Consumer<String> dependency;
    void definitions(Map<String,String> definitions,java.util.function.BiConsumer<String,Value> output) {
        var visiting=new java.util.HashSet<String>();
        var done=new java.util.HashSet<String>();
        dependency=name -> {
            if (!definitions.containsKey(name) || done.contains(name)) return;
            if (!visiting.add(name))
                throw new IllegalArgumentException("Cyclic definition "+name+" (use prev."+name+" for history)");
            var value=compile(definitions.get(name));
            declare(name);
            output.accept(name,value);
            visiting.remove(name);
            done.add(name);
        };
        try { definitions.keySet().forEach(dependency); }
        finally { dependency=null; }
    }

    private Slot slot(String name) {
        Slot s = slots.get(name);
        if (s == null) throw new IllegalArgumentException("Unknown variable " + name);
        return s;
    }
    public void set(String name, double x) { slot(name).value = x; }
    public void set(String name, boolean x) { set(name, x ? 1 : 0); }
    public double get(String name) { return slot(name).value; }
    public Value compile(String text) {
        var p = new Parser(text);
        var v = p.expr();
        if (!p.take("")) throw new IllegalArgumentException("Trailing input in " + text);
        return v;
    }
    public Value[] compile(String[] text) {
        var result = new Value[text.length];
        for (int i=0;i<text.length;i++) result[i] = compile(text[i]);
        return result;
    }

    private static final String[][] OPS={{"||"},{"&&"},{"==","!="},{"<=",">=","<",">"},{"+","-"},{"*","/","%"}};
    private final class Parser {
        final String text;
        int i;
        Parser(String text) { this.text=text; }
        boolean take(String s) {
            while (i<text.length() && Character.isWhitespace(text.charAt(i))) i++;
            if (s.isEmpty()) return i == text.length();
            if (!text.startsWith(s,i)) return false;
            i+=s.length();
            return true;
        }
        void expect(String s) {
            if (!take(s)) throw new IllegalArgumentException("Expected " + s + " at " + i + " in " + text);
        }
        Value expr() {
            var condition=level(0);
            if (!take("?")) return condition;
            var a=expr();
            expect(":");
            var b=expr();
            return () -> condition.test() ? a.get() : b.get();
        }
        Value level(int k) {
            if (k==OPS.length) return primary();
            var a=level(k+1);
            outer: while (true) {
                for (var op:OPS[k]) if (take(op)) {
                    a=binary(op,a,level(k+1));
                    continue outer;
                }
                return a;
            }
        }
        Value primary() {
            if (take("(")) { var a=expr(); expect(")"); return a; }
            if (take("-")) { var a=primary(); return () -> -a.get(); }
            if (take("!")) { var a=primary(); return () -> a.test()?0:1; }
            int start=i;
            while (i<text.length() && (Character.isLetterOrDigit(text.charAt(i)) || "._".indexOf(text.charAt(i))>=0)) i++;
            if (start==i) throw new IllegalArgumentException("Missing term at " + i + " in " + text);
            String name=text.substring(start,i);
            if (Character.isDigit(name.charAt(0)) || name.startsWith(".")) {
                double n=Double.parseDouble(name);
                return () -> n;
            }
            if (!take("(")) {
                if (dependency!=null) dependency.accept(name);
                return slot(name);
            }
            var a=expr();
            if (take(",")) { var b=expr(); expect(")"); return binary(name,a,b); }
            expect(")");
            DoubleUnaryOperator f=switch(name) {
                case "abs" -> Math::abs; case "ceil" -> Math::ceil; case "floor" -> Math::floor;
                case "sin" -> Math::sin; case "cos" -> Math::cos; case "sqrt" -> Math::sqrt;
                default -> throw new IllegalArgumentException("Unknown function " + name);
            };
            return () -> f.applyAsDouble(a.get());
        }
        Value binary(String op,Value a,Value b) {
            if (op.equals("&&")) return () -> a.test() && b.test() ? 1 : 0;
            if (op.equals("||")) return () -> a.test() || b.test() ? 1 : 0;
            DoubleBinaryOperator f=switch(op) {
                case "+" -> Double::sum; case "-" -> (x,y)->x-y; case "*" -> (x,y)->x*y;
                case "/" -> (x,y)->x/y; case "%" -> (x,y)->x%y;
                case "==" -> (x,y)->x==y?1:0; case "!=" -> (x,y)->x!=y?1:0;
                case "<" -> (x,y)->x<y?1:0; case ">" -> (x,y)->x>y?1:0;
                case "<=" -> (x,y)->x<=y?1:0; case ">=" -> (x,y)->x>=y?1:0;
                case "min" -> Math::min; case "max" -> Math::max; case "rem" -> Math::IEEEremainder;
                case "pow" -> Math::pow; case "atan2" -> Math::atan2;
                default -> throw new IllegalArgumentException("Unknown operator " + op);
            };
            return () -> f.applyAsDouble(a.get(),b.get());
        }
    }
}
