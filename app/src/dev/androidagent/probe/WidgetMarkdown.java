package dev.androidagent.probe;

import org.commonmark.node.*;
import org.commonmark.ext.gfm.tables.*;
import org.commonmark.ext.gfm.strikethrough.Strikethrough;
import org.json.*;

/** Parse once before row slicing. No HTML conversion, fetches or executable links. */
public final class WidgetMarkdown {
    private final StringBuilder text=new StringBuilder();
    private final JSONArray spans=new JSONArray();
    private void mark(String kind,int start,int value)throws Exception{if(text.length()>start&&spans.length()<2000)spans.put(new JSONObject().put("kind",kind).put("start",start).put("end",text.length()).put("value",value));}
    private void gap(){if(text.length()>0&&text.charAt(text.length()-1)!='\n')text.append('\n');}
    private void children(Node node,int depth)throws Exception{for(Node child=node.getFirstChild();child!=null;child=child.getNext())walk(child,depth+1);}
    private void walk(Node n,int depth)throws Exception{
        if(depth>64)return;int start=text.length();
        if(n instanceof Text)text.append(MarkdownDocument.literal((Text)n));
        else if(n instanceof SoftLineBreak||n instanceof HardLineBreak)text.append('\n');
        else if(n instanceof Code){text.append(((Code)n).getLiteral());mark("code",start,0);}
        else if(n instanceof FencedCodeBlock){text.append(((FencedCodeBlock)n).getLiteral());mark("code",start,0);gap();}
        else if(n instanceof IndentedCodeBlock){text.append(((IndentedCodeBlock)n).getLiteral());mark("code",start,0);gap();}
        else if(n instanceof Heading){children(n,depth);mark("bold",start,0);mark("heading",start,((Heading)n).getLevel());gap();text.append('\n');}
        else if(n instanceof Paragraph){children(n,depth);gap();if(!(n.getParent() instanceof ListItem))text.append('\n');}
        else if(n instanceof BulletList||n instanceof OrderedList){int number=n instanceof OrderedList?((OrderedList)n).getMarkerStartNumber():1;gap();for(Node item=n.getFirstChild();item!=null;item=item.getNext()){int task=MarkdownDocument.task(item);String bullet=n instanceof OrderedList?(number++)+". ":"• ";text.append(task==1?"☑ ":task==0?"☐ ":bullet);children(item,depth);gap();}text.append('\n');}
        else if(n instanceof BlockQuote){text.append("│ ");children(n,depth);gap();}
        else if(n instanceof TableRow){for(Node cell=n.getFirstChild();cell!=null;cell=cell.getNext()){if(cell!=n.getFirstChild())text.append(" | ");children(cell,depth);}if(n.getParent() instanceof TableHead)mark("bold",start,0);gap();}
        else if(n instanceof ThematicBreak){text.append("────────\n");}
        else if(n instanceof HtmlBlock)text.append(((HtmlBlock)n).getLiteral());
        else if(n instanceof HtmlInline)text.append(((HtmlInline)n).getLiteral());
        else{if(n instanceof Image)text.append("이미지: ");children(n,depth);if(n instanceof StrongEmphasis)mark("bold",start,0);else if(n instanceof Emphasis)mark("italic",start,0);else if(n instanceof Strikethrough)mark("strike",start,0);}
    }
    public static JSONObject render(String source)throws Exception{
        WidgetMarkdown r=new WidgetMarkdown();r.walk(MarkdownDocument.parse(source),0);
        while(r.text.length()>0&&r.text.charAt(r.text.length()-1)=='\n')r.text.setLength(r.text.length()-1);
        return new JSONObject().put("text",r.text.toString()).put("spans",r.spans);
    }
    /** Block identities follow AST order, independent of wrapping and widget width. */
    public static JSONArray blocks(String source)throws Exception{
        JSONArray result=new JSONArray();collect(MarkdownDocument.parse(source),result,0);return result;
    }
    private static void collect(Node parent,JSONArray out,int depth)throws Exception{
        if(depth>32)return;
        for(Node node=parent.getFirstChild();node!=null;node=node.getNext()){
            if(node instanceof BlockQuote||node instanceof ListBlock||node instanceof ListItem){
                // Preserve list/quote presentation unless it contains structural blocks.
                if(structural(node,0)){collect(node,out,depth+1);continue;}
            }
            WidgetMarkdown r=new WidgetMarkdown();r.walk(node,0);
            String kind=node instanceof FencedCodeBlock||node instanceof IndentedCodeBlock?"code":node instanceof TableBlock?"table":node instanceof Heading?"heading":node instanceof BlockQuote?"quote":node instanceof ListBlock?"list":"paragraph";
            String value=r.text.toString();if(!kind.equals("code"))value=value.replaceAll("\\n+$","");
            JSONObject block=new JSONObject().put("kind",kind).put("block",out.length()).put("text",value).put("spans",r.spans).put("markdownRendered",true);
            if(node instanceof FencedCodeBlock)block.put("language",((FencedCodeBlock)node).getInfo());
            if(node instanceof TableBlock){JSONArray rows=new JSONArray();for(Node group=node.getFirstChild();group!=null;group=group.getNext())for(Node row=group.getFirstChild();row!=null;row=row.getNext()){
                JSONArray cells=new JSONArray();for(Node cell=row.getFirstChild();cell!=null;cell=cell.getNext()){WidgetMarkdown c=new WidgetMarkdown();c.children(cell,0);TableCell tc=(TableCell)cell;cells.put(new JSONObject().put("text",c.text.toString()).put("spans",c.spans).put("header",tc.isHeader()).put("align",tc.getAlignment()==null?"LEFT":tc.getAlignment().name()));}rows.put(cells);
            }block.put("cells",rows);}
            out.put(block);
        }
    }
    private static boolean structural(Node node,int depth){if(depth>32)return false;for(Node n=node.getFirstChild();n!=null;n=n.getNext())if(n instanceof TableBlock||n instanceof FencedCodeBlock||n instanceof IndentedCodeBlock||structural(n,depth+1))return true;return false;}
    public static JSONArray slice(JSONArray spans,int start,int end)throws Exception{
        JSONArray result=new JSONArray();for(int i=0;i<spans.length();i++){JSONObject span=spans.getJSONObject(i);int left=Math.max(start,span.getInt("start")),right=Math.min(end,span.getInt("end"));if(left<right)result.put(new JSONObject(span.toString()).put("start",left-start).put("end",right-start));}return result;
    }
}
