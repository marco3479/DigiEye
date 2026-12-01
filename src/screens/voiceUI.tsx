import React from "react";
import { Image, Pressable, Text, View } from "react-native";
import Feather from "@expo/vector-icons/Feather";

import {useTheme} from "./theme";

export type IconName = React.ComponentProps<typeof Feather>["name"];
export function Icon({ name, size = 21, tint }: {name: IconName; size?: number; tint?: string}) {
  const {color} = useTheme();
  return <View importantForAccessibility="no-hide-descendants" pointerEvents="none">
    <Feather name={name} size={size} color={tint ?? color.ink} allowFontScaling={false} />
  </View>;
}
export function Mark() {
  const {s} = useTheme();
  return <Image source={require("../../assets/icon-192.png")} style={s.mark}
    accessible={false} accessibilityElementsHidden importantForAccessibility="no-hide-descendants" />;
}
type ButtonProps = { label: string; action: () => void; icon: IconName; disabled?: boolean; dark?: boolean; hint?: string };
export function Action({ label, action, icon, disabled, dark, hint }: ButtonProps) {
  const {color,s} = useTheme();
  return <Pressable accessibilityRole="button" accessibilityLabel={label} accessibilityHint={hint}
    accessibilityState={{disabled: !!disabled}} disabled={disabled} onPress={action}
    style={({pressed}) => [s.action, dark && s.actionDark, disabled && s.disabled, pressed && s.pressed]}>
    <Icon name={icon} tint={dark ? color.onPlum : color.onPeach} />
    <Text style={[s.buttonText, {color: dark ? color.onPlum : color.onPeach}]}>{label}</Text>
  </Pressable>;
}
export function Row({ label, action, icon, disabled, hint, description, accent, selected }:
  ButtonProps & {description?: string; accent?: string; selected?: boolean}) {
  const {color,s} = useTheme();
  return <Pressable accessibilityRole="button" accessibilityLabel={label} accessibilityHint={hint ?? description}
    accessibilityState={{disabled: !!disabled, selected}} disabled={disabled} onPress={action}
    style={({pressed}) => [s.row, disabled && s.disabled, pressed && s.pressed]}>
    <View style={[s.iconBox, {backgroundColor:accent ?? color.lilac}]}><Icon name={icon} size={20}/></View>
    <View style={s.grow}><Text style={s.rowTitle}>{label}</Text>
      {description ? <Text style={s.description}>{description}</Text> : null}</View>
    <Icon name={selected ? "check" : "chevron-right"} size={18} tint={color.quiet}/>
  </Pressable>;
}
export function Wave({quiet = false}: {quiet?: boolean}) {
  const {color,s} = useTheme();
  const bars = [4,6,9,14,9,6,14,23,32,19,12,24,39,52,35,20,13,24,36,49,40,28,18,11,18,25,16,10,6,4];
  return <View style={s.wave} importantForAccessibility="no-hide-descendants">
    {bars.map((n, i) => <View key={i} style={{height: quiet ? Math.max(3, n * .24) : n, flex: 1, maxWidth: 5, borderRadius: 4,
      backgroundColor: i < 10 ? "#AF94C4" : i < 21 ? "#E8AFAC" : color.peach}} />)}
  </View>;
}
