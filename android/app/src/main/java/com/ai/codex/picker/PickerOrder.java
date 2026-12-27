package com.ai.codex.picker;

import android.content.SharedPreferences;
import java.io.File;
import java.text.Collator;
import java.util.*;

record PickerOrder(Key key,boolean reverse){
    enum Key {
        NAME("按名称"), SIZE("按大小"), DATE("按日期"), TYPE("按类型");
        final String label;Key(String label){this.label=label;}
    }
    static final PickerOrder DEFAULT=new PickerOrder(Key.NAME,false);
    private record Named(PickerTree.Entry entry, String name, String type) {}

    /** File.getName() can allocate a substring. Extract it once per entry, not per comparison. */
    void sort(List<PickerTree.Entry> entries) {
        if (entries.size() < 2) return;
        Collator collator = Collator.getInstance();
        Named[] rows = new Named[entries.size()];
        for (int i = 0; i < rows.length; i++) {
            var entry = entries.get(i);
            String name = entry.file().getName();
            String type = key == Key.TYPE && !entry.folder() ? extension(name) : "";
            rows[i] = new Named(entry, name, type);
        }
        Arrays.sort(rows, (a, b) -> {
            if (a.entry.folder() != b.entry.folder()) return a.entry.folder() ? -1 : 1;
            int order = switch (key) {
                case SIZE -> a.entry.folder() ? 0 : Long.compare(a.entry.bytes(), b.entry.bytes());
                case DATE -> Long.compare(a.entry.modified(), b.entry.modified());
                case TYPE -> a.type.compareTo(b.type);
                case NAME -> 0;
            };
            if (order == 0) order = collator.compare(a.name, b.name);
            if (order == 0) order = a.name.compareTo(b.name);
            return reverse ? -Integer.signum(order) : Integer.signum(order);
        });
        for (int i = 0; i < rows.length; ++i) entries.set(i, rows[i].entry);
    }

    private static String extension(String s){
        int dot=s.lastIndexOf('.');return dot<=0?"":s.substring(dot+1).toLowerCase(Locale.ROOT);
    }
    private String encode(){return key.name()+(reverse?"-":"+");}
    private static PickerOrder decode(String s){
        if(s!=null)for(Key k:Key.values()){
            if(s.equals(k.name()+"+"))return new PickerOrder(k,false);
            if(s.equals(k.name()+"-"))return new PickerOrder(k,true);
        }return DEFAULT;
    }
    static final class Store {
        private final SharedPreferences prefs;
        private final Map<String,PickerOrder> local=new TreeMap<>();private PickerOrder global;
        Store(SharedPreferences p){
            prefs=p;global=decode(p.getString("default",null));
            p.getAll().forEach((k,v)->{if(k.startsWith("/")&&v instanceof String)local.put(k,decode((String)v));});
        }
        PickerOrder forDir(File d){return local.getOrDefault(d.getPath(),global);}
        boolean isLocal(File d){return local.containsKey(d.getPath());}
        List<String> folders(){return new ArrayList<>(local.keySet());}
        void save(File d,PickerOrder order,boolean onlyHere){
            SharedPreferences.Editor e=prefs.edit();String key=d.getPath();
            if(onlyHere){local.put(key,order);e.putString(key,order.encode());}
            else{local.remove(key);global=order;e.remove(key).putString("default",order.encode());}e.apply();
        }
        void clear(Collection<String> keys){
            SharedPreferences.Editor e=prefs.edit();for(String k:keys)if(local.remove(k)!=null)e.remove(k);e.apply();
        }
    }
}
