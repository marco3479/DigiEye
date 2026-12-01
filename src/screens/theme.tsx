import React, {createContext, useContext, useState} from "react";
import {StyleSheet, useColorScheme} from "react-native";
import Phone from "../../modules/accessibility-capture";

export type AppearanceMode = "System" | "Light" | "Dark";
const light = {
  paper: "#F8F5EF", surface: "#FFFDFA", ink: "#28212F", quiet: "#655D68",
  line: "#DCD5CF", plum: "#33253E", peach: "#FFD3A8", blush: "#F4E2D7",
  lilac: "#EBE4F1", green: "#D8EFE6", teal: "#225B50", danger: "#852E37",
  onPlum: "#FFFDFA", onPeach: "#28212F", heroDetail: "#F3E8F2",
};

const dark: typeof light = {
  paper: "#17141C", surface: "#241F29", ink: "#F5EFF7", quiet: "#C8BDCD",
  line: "#514655", plum: "#44324F", peach: "#FFD3A8", blush: "#513B35",
  lilac: "#3A3042", green: "#253F38", teal: "#A6DFCA", danger: "#FFABB1",
  onPlum: "#FFFDFA", onPeach: "#28212F", heroDetail: "#F3E8F2",
};
function styles(color: typeof light) {
  return StyleSheet.create({
    fill: {flex:1, backgroundColor:color.paper}, grow: {flex:1, minWidth:0},
    page: {paddingHorizontal:20, paddingTop:8, paddingBottom:24, gap:16},
    header: {paddingHorizontal:20, paddingVertical:5, minHeight:58, flexDirection:"row",alignItems:"center",justifyContent:"space-between"},
    brand: {flexDirection:"row",alignItems:"center",gap:9}, brandText: {fontSize:25, fontWeight:"bold", color:color.ink, letterSpacing:-1},
    mark: {width:32,height:32,borderRadius:10},
    heading: {fontSize:32,fontWeight:"bold",letterSpacing:-1,color:color.ink},
    sectionTitle: {fontSize:20,fontWeight:"700",letterSpacing:-0.4,color:color.ink},
    group: {borderRadius:18, borderWidth:1, borderColor:color.line, backgroundColor:color.surface,overflow:"hidden"},
    stack: {gap:8}, row: {flexDirection:"row",gap:12,alignItems:"center",minHeight:54,paddingHorizontal:14,paddingVertical:9},
    divider: {height:1,backgroundColor:color.line,marginHorizontal:14},
    iconBox: {width:35,height:35,borderRadius:11,alignItems:"center",justifyContent:"center"},
    rowTitle: {fontSize:17,fontWeight:"600",color:color.ink,flexShrink:1},
    description: {fontSize:15,color:color.quiet,marginTop:3}, body: {fontSize:17,color:color.ink},
    detailBox:{borderLeftColor:color.teal,borderLeftWidth:3,paddingLeft:13,paddingVertical:5},
    buttonText:{fontSize:18,fontWeight:"700",color:color.ink,flexShrink:1,textAlign:"center"},
    action:{minHeight:52, paddingHorizontal:16,paddingVertical:12,flexDirection:"row",gap:10,alignItems:"center",justifyContent:"center",borderRadius:14,backgroundColor:color.peach},
    actionDark:{backgroundColor:color.plum}, pressed:{opacity:0.73},disabled:{opacity:0.55},
    hero:{backgroundColor:color.plum,borderRadius:24,padding:20,gap:10},
    heroLabel:{fontSize:14,fontWeight:"600",color:color.heroDetail,letterSpacing:.4},
    heroTitle:{fontSize:36,fontWeight:"bold",letterSpacing:-1.3,color:color.onPlum},
    wave:{height:57,flexDirection:"row",alignItems:"center",justifyContent:"center",gap:4,marginVertical:1},
    nav:{flexDirection:"row",borderTopWidth:1,borderColor:color.line,backgroundColor:color.paper,paddingVertical:4},
    tab:{flex:1, minHeight:54,paddingHorizontal:2,alignItems:"center",justifyContent:"center",gap:3},
    tabIcon:{minWidth:55,borderRadius:15,alignItems:"center",paddingVertical:3},
    tabText:{fontSize:13,color:color.quiet}, selectedText:{fontWeight:"700",color:color.ink},
    input:{borderColor:color.quiet,borderWidth:1,color:color.ink,fontSize:18,minHeight:52,padding:12,borderRadius:12,backgroundColor:color.surface},
    toggle:{paddingVertical:5,paddingHorizontal:9,borderRadius:12,fontWeight:"700",fontSize:14,color:color.ink,backgroundColor:color.lilac},
    context:{padding:15,gap:6,backgroundColor:color.lilac,borderRadius:14},
});
}

const themes = {
  light: {color: light, s: styles(light), isDark: false},
  dark: {color: dark, s: styles(dark), isDark: true},
};
const Theme = createContext<null | (typeof themes.light & {
  mode: AppearanceMode; choose: (mode: AppearanceMode) => void;
})>(null);

export function ThemeProvider({children}: {children: React.ReactNode}) {
  const system = useColorScheme();
  const [mode, setMode] = useState<AppearanceMode>(() => {
    const saved = Phone.appearanceMode?.();
    return saved === "Light" || saved === "Dark" ? saved : "System";
  });
  const theme = mode === "Dark" || (mode === "System" && system === "dark") ? themes.dark : themes.light;
  function choose(next: AppearanceMode) {
    Phone.setAppearanceMode(next);
    setMode(next);
  }
  return <Theme.Provider value={{...theme, mode, choose}}>{children}</Theme.Provider>;
}

export function useTheme() {
  const theme = useContext(Theme);
  if (!theme) throw new Error("Missing DigiEye theme provider");
  return theme;
}
