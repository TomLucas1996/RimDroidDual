// SPDX-License-Identifier: GPL-3.0-or-later
//
// Bills of a selected work table (the game's Bills tab, which sits in the inspect pane the top screen
// hides): the list, adding one from the table's recipes, and per bill suspend, delete, order, repeat
// mode and count. The game's own bill dialog (ingredients, workers, where to store) opens on request.
//
// State: "bills" {n, max, list[{l, ic, susp, prod, mode, modeL, c, t, info, st}], recipes[{l, ic}]}
// Command: bill {a: add|del|susp|up|down|mode|cnt|details, i, d}

using System;
using System.Collections;
using System.Collections.Generic;
using System.Text.Json;

internal static partial class DualBridge
{
    const int MaxBills = 15;   // as ITab_Bills

    static object billTable;

    static object BillTableOf(IList selected)
    {
        if (selected == null || selected.Count != 1) return null;
        object t = selected[0];
        if (t == null || (tPawn != null && tPawn.IsInstanceOfType(t))) return null;   // medical bills: not here
        object stack = Mem(t, "billStack");
        return stack != null ? t : null;
    }

    static List<object> TableRecipes(object table)
    {
        var list = new List<object>();
        foreach (object r in List(Mem(Mem(table, "def"), "AllRecipes")))
        {
            bool now = Mem(r, "AvailableNow") is bool a && a;
            bool on = true;
            try { on = InvokeOpt(r, r.GetType(), "AvailableOnNow", table, null) is bool b ? b : true; } catch { }
            if (now && on) list.Add(r);
        }
        return list;
    }

    static void WriteBills(Utf8JsonWriter w, IList selected)
    {
        object table;
        try { table = BillTableOf(selected); } catch { table = null; }
        billTable = table;
        if (table == null) return;
        object stack = Mem(table, "billStack");
        List<object> bills = List(Mem(stack, "Bills"));
        w.WriteStartObject("bills");
        try
        {
            w.WriteNumber("n", bills.Count);
            w.WriteNumber("max", MaxBills);
            w.WriteStartArray("list");
            foreach (object b in bills)
            {
                w.WriteStartObject();
                w.WriteString("l", StripTags(Mem(b, "LabelCap")?.ToString() ?? Label(b)));
                int ic = IconId(Mem(Mem(Mem(b, "recipe"), "ProducedThingDef"), "uiIcon"));
                if (ic >= 0) w.WriteNumber("ic", ic);
                if (Mem(b, "suspended") is bool s && s) w.WriteBoolean("susp", true);
                object mode = Mem(b, "repeatMode");
                if (mode != null)
                {
                    w.WriteBoolean("prod", true);
                    w.WriteString("mode", DefName(mode));
                    w.WriteString("modeL", Cap(Label(mode)));
                    w.WriteNumber("c", Convert.ToInt32(Mem(b, "repeatCount") ?? 0));
                    w.WriteNumber("t", Convert.ToInt32(Mem(b, "targetCount") ?? 0));
                    string info = null;
                    try { info = Mem(b, "RepeatInfoText") as string; } catch { }
                    if (!string.IsNullOrEmpty(info)) w.WriteString("info", StripTags(info));
                }
                string st = null;
                try { st = Mem(b, "StatusString") as string; } catch { }
                if (!string.IsNullOrEmpty(st)) w.WriteString("st", StripTags(st));
                w.WriteEndObject();
            }
            w.WriteEndArray();
            w.WriteStartArray("recipes");
            foreach (object r in TableRecipes(table))
            {
                w.WriteStartObject();
                w.WriteString("l", StripTags(Mem(r, "LabelCap")?.ToString() ?? Label(r)));
                int ic = IconId(Mem(Mem(r, "ProducedThingDef"), "uiIcon"));
                if (ic >= 0) w.WriteNumber("ic", ic);
                w.WriteEndObject();
            }
            w.WriteEndArray();
        }
        catch (Exception e) { LogOnce("bills", "bills: " + (e.InnerException ?? e).Message); }
        w.WriteEndObject();
    }

    static void BillCommand(JsonElement c)
    {
        object table = billTable;
        if (table == null) return;
        object stack = Mem(table, "billStack");
        List<object> bills = List(Mem(stack, "Bills"));
        string a = Str(c, "a");
        int i = Int(c, "i");
        if (a == "add")
        {
            List<object> recipes = TableRecipes(table);
            if (i < 0 || i >= recipes.Count || bills.Count >= MaxBills) return;
            object recipe = recipes[i];
            Type util = game.GetType("RimWorld.BillUtility");
            object bill = util != null ? InvokeOpt(null, util, "MakeNewBill", recipe) : null;   // an extension method
            if (bill == null) { Log(4, "bill: MakeNewBill failed"); return; }
            Invoke(stack, "AddBill", bill);
            return;
        }
        if (i < 0 || i >= bills.Count) return;
        object b = bills[i];
        switch (a)
        {
            case "del": Invoke(stack, "Delete", b); break;
            case "susp": SetMem(b, Settable(b.GetType(), "suspended"), !(Mem(b, "suspended") is bool s && s)); break;
            case "up": Invoke(stack, "Reorder", b, -1); break;
            case "down": Invoke(stack, "Reorder", b, 1); break;
            case "mode":
            {
                Type defOf = game.GetType("RimWorld.BillRepeatModeDefOf");
                object count = defOf?.GetField("RepeatCount")?.GetValue(null);
                object target = defOf?.GetField("TargetCount")?.GetValue(null);
                object forever = defOf?.GetField("Forever")?.GetValue(null);
                object cur = Mem(b, "repeatMode");
                if (cur == null) break;
                object next = ReferenceEquals(cur, count) ? forever : ReferenceEquals(cur, forever) ? target : count;
                // "Until you have X" needs something to count (the game hides it for recipes without a product).
                if (ReferenceEquals(next, target) && Mem(Mem(b, "recipe"), "ProducedThingDef") == null) next = count;
                if (next != null) SetMem(b, Settable(b.GetType(), "repeatMode"), next);
                break;
            }
            case "cnt":
            {
                int d = Int(c, "d");
                bool target = DefName(Mem(b, "repeatMode") ?? "") == "TargetCount";
                string f = target ? "targetCount" : "repeatCount";
                int v = Convert.ToInt32(Mem(b, f) ?? 0) + d;
                SetMem(b, Settable(b.GetType(), f), Math.Max(target ? 1 : 0, v));
                break;
            }
            case "details":
            {
                object dlg = InvokeOpt(b, b.GetType(), "GetBillDialog");
                if (dlg != null) Invoke(Get(pWindowStack, null), "Add", dlg);
                break;
            }
        }
    }
}
