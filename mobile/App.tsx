import { useReducer, useState, type ReactNode } from 'react';
import { KeyboardAvoidingView, Platform, Pressable, SafeAreaView, ScrollView, StatusBar as NativeStatusBar, StyleSheet, Text, TextInput, View } from 'react-native';
import { StatusBar } from 'expo-status-bar';
import { initialPreview, SECTIONS, updatePreview } from './src/preview-state.mjs';
import { DESKTOP_ACTIONS, initialFeatures, updateFeatures } from './src/feature-state.mjs';

function Button({ label, onPress, disabled = false, selected = false }: { label: string; onPress: () => void; disabled?: boolean; selected?: boolean }) {
  return <Pressable accessibilityRole="button" accessibilityState={{ disabled, selected }} disabled={disabled} onPress={onPress}
    style={[styles.button, selected && styles.selected, disabled && styles.disabled]}><Text style={styles.buttonText}>{label}</Text></Pressable>;
}
function Panel({ title, children }: { title: string; children: ReactNode }) {
  return <View style={styles.panel}><Text accessibilityRole="header" style={styles.subtitle}>{title}</Text>{children}</View>;
}
export default function App() {
  const [state, dispatch] = useReducer(updatePreview, undefined, initialPreview);
  const [features, change] = useReducer(updateFeatures, undefined, initialFeatures);
  const [message, setMessage] = useState('');
  const [memoryDraft, setMemoryDraft] = useState(features.memory ?? '');
  const [confirmDelete, setConfirmDelete] = useState(false);
  const [confirmReset, setConfirmReset] = useState(false);
  function reset() {
    dispatch({ type: 'reset' }); change({ type: 'reset' }); setMessage('');
    setMemoryDraft(initialFeatures().memory ?? ''); setConfirmDelete(false); setConfirmReset(false);
  }
  return <SafeAreaView style={styles.safe}>
    <StatusBar style="light" />
    <KeyboardAvoidingView style={styles.flex} behavior={Platform.OS === 'ios' ? 'padding' : undefined}>
      <View style={styles.header}><Text style={styles.brand}>JARVIS</Text><Text style={styles.badge}>OFFLINE FIXTURE</Text></View>
      <View style={styles.nav} accessibilityLabel="Workspace navigation">
        {SECTIONS.map(section => <Button key={section} label={section} selected={state.section === section} onPress={() => {
          if (state.section === 'Voice' && section !== 'Voice') change({ type: 'voice-reset' });
          setConfirmDelete(false); setConfirmReset(false); dispatch({ type: 'navigate', section });
        }} />)}
      </View>
      <ScrollView key={state.section} keyboardShouldPersistTaps="handled" contentContainerStyle={styles.content}>
        <Text accessibilityRole="header" style={styles.heading}>{state.section}</Text>
        <Text style={styles.muted}>Synthetic examples only. No real accounts, AI requests or external actions.</Text>
        {state.section === 'Chat' && <>
          {state.messages.length === 0 && <Panel title="Start a sample conversation"><Text style={styles.text}>Ask a sample question to see the local fixture response.</Text></Panel>}
          {state.messages.map((item, i) => <Panel key={i} title={item.role === 'user' ? 'You' : 'JARVIS — sample'}><Text style={styles.text}>{item.text}</Text></Panel>)}
          <TextInput accessibilityLabel="Sample message" placeholder="Type a synthetic message" placeholderTextColor="#9ca3af" value={message} onChangeText={setMessage} maxLength={4000} multiline style={styles.input} />
          <Button label="Send sample" disabled={!message.trim() || state.messages.length >= 100} onPress={() => { dispatch({ type: 'send', text: message }); setMessage(''); }} />
          {state.messages.length >= 100 && <Text style={styles.muted}>Sample history limit reached. Reset in Settings.</Text>}
        </>}
        {state.section === 'Tasks' && state.tasks.map(task => <Panel key={task.id} title={task.title}>
          <Text style={styles.text}>Status: {task.state}</Text><View style={styles.actions}>
            <Button label="Approve sample" disabled={task.state !== 'PENDING'} onPress={() => dispatch({ type: 'decide', id: task.id, decision: 'APPROVED' })} />
            <Button label="Reject sample" disabled={task.state !== 'PENDING'} onPress={() => dispatch({ type: 'decide', id: task.id, decision: 'REJECTED' })} />
          </View><Text style={styles.muted}>No task executes.</Text></Panel>)}
        {state.section === 'Memory' && <Panel title="Sample memory">
          <Text style={styles.text}>{features.memory ?? 'No sample memory saved.'}</Text>
          <TextInput accessibilityLabel="Sample memory text" value={memoryDraft} onChangeText={setMemoryDraft} maxLength={512} multiline style={styles.input} />
          <Button label="Save sample" disabled={!memoryDraft.trim() || memoryDraft.trim() === features.memory} onPress={() => { change({ type: 'memory-save', text: memoryDraft }); setConfirmDelete(false); }} />
          {confirmDelete ? <View style={styles.actions}><Button label="Confirm sample deletion" onPress={() => { change({ type: 'memory-delete' }); setMemoryDraft(''); setConfirmDelete(false); }} /><Button label="Cancel" onPress={() => setConfirmDelete(false)} /></View> : <Button label="Delete sample" disabled={features.memory === null} onPress={() => setConfirmDelete(true)} />}
        </Panel>}
        {state.section === 'Voice' && <Panel title="Voice workflow simulation">
          <Text style={styles.muted}>No microphone access, speech recognition or audio output in this mobile preview.</Text>
          {features.voice >= 1 && <Text style={styles.text}>Sample transcript: Hello JARVIS.</Text>}
          {features.voice >= 2 && <Text style={styles.text}>Sample reply: Hello! How can I help?</Text>}
          {features.voice >= 3 && <Text style={styles.text}>Simulated speech stage complete. No audio generated.</Text>}
          <Button label={['Simulate transcript', 'Simulate reply', 'Simulate speech', 'Simulation complete'][features.voice]} disabled={features.voice === 3} onPress={() => change({ type: 'voice-next' })} />
          <Button label="Reset voice preview" onPress={() => change({ type: 'voice-reset' })} />
        </Panel>}
        {state.section === 'Desktop' && <Panel title="Review a sample desktop action">
          <View style={styles.actions}>{DESKTOP_ACTIONS.map(action => <Button key={action} label={action} selected={features.desktop.action === action} onPress={() => change({ type: 'desktop-select', action })} />)}</View>
          <Text style={styles.text}>{features.desktop.action} — {features.desktop.status}</Text>
          <View style={styles.actions}><Button label="Approve sample" disabled={features.desktop.status !== 'PENDING'} onPress={() => change({ type: 'desktop-decide', decision: 'APPROVED' })} /><Button label="Reject sample" disabled={features.desktop.status !== 'PENDING'} onPress={() => change({ type: 'desktop-decide', decision: 'REJECTED' })} /></View>
          <Button label="Simulate action" disabled={features.desktop.status !== 'APPROVED'} onPress={() => change({ type: 'desktop-simulate' })} />
          <Text style={styles.muted}>No Windows commands or remote screen capture.</Text>
        </Panel>}
        {state.section === 'Jobs' && <>
          <Text style={styles.text}>Sample related roles. No skill match is required to shortlist these examples.</Text>
          {features.jobs.map(job => <Panel key={job.id} title={job.role}><Text style={styles.text}>{job.stage} · Fictional listing</Text><Button label="Shortlist sample" disabled={job.stage !== 'DISCOVERED'} onPress={() => change({ type: 'job-shortlist', id: job.id })} /></Panel>)}
          <Panel title="Naukri profile"><Text style={styles.muted}>Profile updates and applications are unavailable. The Java/Python Jobs workflow is not connected.</Text></Panel>
        </>}
        {state.section === 'Settings' && <>
          <Panel title="Workspace mode"><Text style={styles.text}>Local preview · No sign-in</Text><Text style={styles.muted}>Backend health not checked. No persisted user data.</Text></Panel>
          <Panel title="Reset sample data">{confirmReset ? <View style={styles.actions}><Button label="Confirm reset" onPress={reset} /><Button label="Cancel" onPress={() => setConfirmReset(false)} /></View> : <Button label="Reset all samples" onPress={() => setConfirmReset(true)} />}</Panel>
        </>}
      </ScrollView>
    </KeyboardAvoidingView>
  </SafeAreaView>;
}
const styles = StyleSheet.create({
  safe: { flex: 1, backgroundColor: '#090b0e', paddingTop: Platform.OS === 'android' ? NativeStatusBar.currentHeight ?? 24 : 0 },
  flex: { flex: 1 }, header: { padding: 16, flexDirection: 'row', flexWrap: 'wrap', alignItems: 'center', justifyContent: 'space-between', gap: 8 },
  brand: { color: '#94d9c0', fontWeight: '700', fontSize: 21, letterSpacing: 3 }, badge: { color: '#d5b995', fontSize: 12 },
  nav: { flexDirection: 'row', flexWrap: 'wrap', gap: 6, paddingHorizontal: 12, paddingBottom: 12, borderBottomWidth: 1, borderColor: '#29343b' },
  button: { backgroundColor: '#151d23', borderColor: '#40534b', borderWidth: 1, borderRadius: 8, paddingVertical: 11, paddingHorizontal: 12, minHeight: 44, justifyContent: 'center' },
  selected: { backgroundColor: '#284a3d', borderColor: '#94d9c0' }, disabled: { opacity: 0.45 }, buttonText: { color: '#eef0f2', fontSize: 14, fontWeight: '500' },
  content: { padding: 16, paddingBottom: 48, gap: 12 }, heading: { color: '#eef0f2', fontSize: 30, fontWeight: '600' },
  subtitle: { color: '#94d9c0', fontSize: 17, fontWeight: '600' }, text: { color: '#eef0f2', fontSize: 15, lineHeight: 22 }, muted: { color: '#a5aeb8', fontSize: 14, lineHeight: 21 },
  panel: { gap: 12, padding: 14, borderRadius: 12, borderWidth: 1, borderColor: '#28323a', backgroundColor: '#11151a' },
  actions: { flexDirection: 'row', flexWrap: 'wrap', gap: 8 }, input: { color: '#eef0f2', backgroundColor: '#151d23', borderWidth: 1, borderColor: '#40534b', borderRadius: 8, padding: 12, minHeight: 56, textAlignVertical: 'top' },
});
