export const lessons = {
  overview: "I can help with writing, organizing files, recording memos and using apps. Say “Teach me about files” or “Help me write a note.” Which would you like to try?",
  home: "DigiEye Home is a private place for folders and text files on this phone. To explore it, say “What is in DigiEye Home?” To practice, say “Make a folder called Trips in DigiEye Home.” You can rename an item, move it to Recently deleted, or ask me to restore it.",
  writing: "Start with a title and the words to save. Try “Create a note called Weekend. Write bring fresh bread.” Then ask me to read the saved note. You can ask to replace a word or undo the last edit.",
  communication: "You can find or edit a contact, prepare a call or text, or open a WhatsApp draft. Try “Prepare a text to Robin saying I am on my way.” Wait for the number and message. Say “No gracias” or “Never mind” to cancel. WhatsApp handles the final Send.",
  memos: "Say “Record.” With hands-free on, this works even if your phone is locked. Speak after the tone. Take as much time as you need. Say “Stop recording” or “I’m all done recording” or “Deja de grabar” to save. With DigiEye accessibility enabled, press Volume Down three times quickly to stop and save. Say “Play the recording” to hear your own voice. Ask me to read the transcript, summarize it, or turn it into a file.",
  apps: "Ask “Which speaker are you using?” or “Switch to speakerphone.” Try “Open Settings and find my screen timeout.” With Hey Digi across apps enabled, ask “What is on this screen?” or “Find the sound settings.” If screen assistance is unavailable, ask the person who set up the phone to enable it. You can also ask to go to the Android Home screen.",
  connected: "Try “Read my WhatsApp chats,” “Read the next post on Facebook,” or “Draft an email in Gmail.” With a connected account I can search Gmail or read your X timeline directly. To pick up earlier work, say “Continue our last conversation” or “Find our conversation about ringtones.” Say “Remember that I prefer short summaries,” then later “What do you remember about my preferences?” Which would you like to explore?",
  controls: "Once hands-free is set up, say “Hey Digi.” After my greeting, tell me what you want in your own words. Try “What can you help me with?” For a forecast, ask “Will it rain tomorrow in Boston?” A quiet pulse means I’m still working. You can speak while you hear it. Say “Bye Digi” when you’re finished. I’ll wait for the next “Hey Digi.”",
} as const;

export function lesson(topic: string,name="Digi"): string {
  return (Object.hasOwn(lessons, topic) ? lessons[topic as keyof typeof lessons] : lessons.overview).replace(/\bDigi\b/g,name);
}
