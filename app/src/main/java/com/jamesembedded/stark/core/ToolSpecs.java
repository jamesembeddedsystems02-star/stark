package com.jamesembedded.stark.core;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** What the model is told it can do. Each name is handled in PhoneTools.run. */
public final class ToolSpecs {
    private ToolSpecs() {}

    public static JSONArray all() throws JSONException {
        JSONArray a = new JSONArray();
        a.put(tool("set_alarm", "Set an alarm in the phone's clock app for the next time this clock time occurs.",
                "hour:integer:Hour, 0-23", "minute:integer:Minute, 0-59", "label:string?:Short label"));
        a.put(tool("set_timer", "Start a countdown timer.", "seconds:integer:Length in seconds, 1-86400", "label:string?:Short label"));
        a.put(tool("open_app", "Open an installed app by name.", "name:string:App name, such as YouTube"));
        a.put(tool("open_url", "Open a web page in the browser. The user is asked first.", "url:string:Full https address"));
        a.put(tool("web_search", "Open a web search in the browser for the user. You cannot see the results.", "query:string:Search words"));
        a.put(tool("wikipedia", "Look up facts on English Wikipedia. Returns short article extracts you can use.", "query:string:Topic"));
        a.put(tool("get_weather", "Current weather and a 3-day forecast.", "city:string:City name"));
        a.put(tool("get_battery", "Battery level and whether the phone is charging."));
        a.put(tool("flashlight", "Turn the flashlight on or off.", "on:boolean:true for on"));
        a.put(tool("set_volume", "Set media volume.", "percent:integer:0-100"));
        a.put(tool("save_note", "Save a note or something the user asks you to remember.", "text:string:The note"));
        a.put(tool("list_notes", "Read all saved notes with their numbers."));
        a.put(tool("delete_note", "Delete one note. Call list_notes first. The user is asked first.", "number:integer:Number from list_notes"));
        a.put(tool("add_calendar_event", "Open the calendar with an event filled in. The user must press save.",
                "title:string:Event title", "start:string:Local start, yyyy-MM-dd HH:mm", "minutes:integer?:Duration, default 60", "location:string?:Place"));
        a.put(tool("compose_sms", "Open a text message filled in. The user must press send.", "text:string:Message", "number:string?:Phone number, only if the user gave it"));
        a.put(tool("dial", "Open the dialler with a number filled in. The user must press call.", "number:string:Phone number the user gave"));
        a.put(tool("open_map", "Show a place in the maps app.", "place:string:Address or place name"));
        return a;
    }

    private static JSONObject tool(String name, String description, String... params) throws JSONException {
        JSONObject props = new JSONObject();
        JSONArray required = new JSONArray();
        for (String p : params) {
            String[] f = p.split(":", 3);
            boolean optional = f[1].endsWith("?");
            props.put(f[0], new JSONObject().put("type", f[1].replace("?", "")).put("description", f[2]));
            if (!optional) required.put(f[0]);
        }
        JSONObject schema = new JSONObject().put("type", "object").put("properties", props).put("required", required);
        return new JSONObject().put("type", "function").put("function",
                new JSONObject().put("name", name).put("description", description).put("parameters", schema));
    }
}
