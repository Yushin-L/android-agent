package dev.androidagent.probe;

import java.net.URI;
import java.util.*;
import org.commonmark.Extension;
import org.commonmark.node.*;
import org.commonmark.parser.Parser;
import org.commonmark.ext.gfm.tables.TablesExtension;
import org.commonmark.ext.gfm.strikethrough.StrikethroughExtension;

public final class MarkdownDocument {
    /** GFM task markers only at the start of a list item's first paragraph. */
    public static int task(Node item){
        if(!(item instanceof ListItem)||!(item.getFirstChild() instanceof Paragraph))return -1;
        Node first=item.getFirstChild().getFirstChild();if(!(first instanceof Text))return -1;
        String s=((Text)first).getLiteral();
        if(s.length()<3||s.charAt(0)!='['||s.charAt(2)!=']'||(s.length()>3&&!Character.isWhitespace(s.charAt(3))))return -1;
        return s.charAt(1)==' '?0:s.charAt(1)=='x'||s.charAt(1)=='X'?1:-1;
    }
    public static String literal(Text text){
        Node paragraph=text.getParent();String s=text.getLiteral();
        if(paragraph instanceof Paragraph&&paragraph.getFirstChild()==text&&paragraph.getParent()!=null&&paragraph.getParent().getFirstChild()==paragraph&&task(paragraph.getParent())>=0)
            return s.substring(s.length()>3?4:3);
        return s;
    }
    public static final int RENDER_LIMIT=200000;
    public static Node parse(String source){
        List<Extension> extensions=Arrays.asList(TablesExtension.create(),StrikethroughExtension.create());
        return Parser.builder().extensions(extensions).build().parse(source);
    }
    public static boolean webLink(String value){
        try{URI u=new URI(value);return ("https".equalsIgnoreCase(u.getScheme())||"http".equalsIgnoreCase(u.getScheme()))&&u.getHost()!=null&&u.getUserInfo()==null;}
        catch(Exception e){return false;}
    }
}
