# What the emulator checks of the transcription need on the PC: a long dictation spoken by
# Windows' own French voice, and a word-by-word comparison of the app's text with what was said.
# Dot-sourced by check-on-emulator.ps1.

Add-Type -AssemblyName System.Speech
Add-Type -TypeDefinition @'
public static class SpeechCheck {
    public static void AddNoise(byte[] pcm, int seed, double level) {
        var random = new System.Random(seed);
        for (int i = 0; i + 1 < pcm.Length; i += 2) {
            int s = (short)(pcm[i] | (pcm[i + 1] << 8));
            s += (int)((random.NextDouble() * 2 - 1) * level);
            if (s > 32767) s = 32767; if (s < -32768) s = -32768;
            pcm[i] = (byte)s; pcm[i + 1] = (byte)(s >> 8);
        }
    }

    static string[] Words(string text) {
        var words = new System.Collections.Generic.List<string>();
        var word = new System.Text.StringBuilder();
        foreach (char c in text.ToLowerInvariant() + " ") {
            if (char.IsLetterOrDigit(c)) word.Append(c);
            else if (word.Length > 0) { words.Add(word.ToString()); word.Clear(); }
        }
        return words.ToArray();
    }

    // Word edit distance between the text and the reference, or the start of the reference that
    // fits the text best when prefix is set. Returns the reference words compared, the edits,
    // and the deletions among them: the words said that are missing from the text.
    public static int[] Compare(string reference, string text, bool prefix) {
        string[] r = Words(reference), t = Words(text);
        var cost = new int[t.Length + 1]; var lost = new int[t.Length + 1];
        for (int j = 0; j <= t.Length; j++) cost[j] = j;
        int[] best = null;
        for (int i = 1; i <= r.Length; i++) {
            var next = new int[t.Length + 1]; var nextLost = new int[t.Length + 1];
            next[0] = i; nextLost[0] = i;
            for (int j = 1; j <= t.Length; j++) {
                int substitute = cost[j - 1] + (r[i - 1] == t[j - 1] ? 0 : 1), delete = cost[j] + 1, insert = next[j - 1] + 1;
                if (substitute <= delete && substitute <= insert) { next[j] = substitute; nextLost[j] = lost[j - 1]; }
                else if (delete <= insert) { next[j] = delete; nextLost[j] = lost[j] + 1; }
                else { next[j] = insert; nextLost[j] = nextLost[j - 1]; }
            }
            cost = next; lost = nextLost;
            if (best == null || !prefix || cost[t.Length] < best[1]) best = new[] { i, cost[t.Length], lost[t.Length] };
        }
        return best ?? new[] { 0, t.Length, 0 };
    }
}
'@

# Writes the dictation to $path (16-bit mono WAV at 48 kHz, like a phone's microphone) and
# returns its length in seconds: each paragraph of $textFile, then a pause whose length cycles
# from 0.8 s to 45 s, with a faint noise (about -63 dBFS) so that no pause is digital silence.
function New-SpeechRecording([string]$textFile, [string]$path) {
    $rate = 48000
    $pauses = 1.5, 4, 0.8, 12, 2.5, 45, 3, 1, 6, 2
    $voice = New-Object System.Speech.Synthesis.SpeechSynthesizer
    $voice.SelectVoice('Microsoft Hortense Desktop')
    $format = New-Object System.Speech.AudioFormat.SpeechAudioFormatInfo($rate, [System.Speech.AudioFormat.AudioBitsPerSample]::Sixteen, [System.Speech.AudioFormat.AudioChannel]::Mono)
    $pcm = New-Object System.IO.MemoryStream
    $pcm.Write((New-Object byte[] ($rate * 2)), 0, $rate * 2)
    $i = 0
    foreach ($paragraph in (Get-Content -Encoding UTF8 $textFile | Where-Object { $_.Trim() })) {
        $part = New-Object System.IO.MemoryStream
        $voice.SetOutputToAudioStream($part, $format)
        $voice.Speak($paragraph)
        $voice.SetOutputToNull()
        $bytes = $part.ToArray(); $pcm.Write($bytes, 0, $bytes.Length)
        $silence = New-Object byte[] ([int]($rate * $pauses[$i % $pauses.Count]) * 2); $pcm.Write($silence, 0, $silence.Length)
        $i++
    }
    $voice.Dispose()
    $data = $pcm.ToArray()
    [SpeechCheck]::AddNoise($data, 7, 30)
    $header = New-Object byte[] 44
    [Text.Encoding]::ASCII.GetBytes('RIFF').CopyTo($header, 0); [BitConverter]::GetBytes([uint32](36 + $data.Length)).CopyTo($header, 4)
    [Text.Encoding]::ASCII.GetBytes('WAVEfmt ').CopyTo($header, 8); [BitConverter]::GetBytes([uint32]16).CopyTo($header, 16)
    [BitConverter]::GetBytes([uint16]1).CopyTo($header, 20); [BitConverter]::GetBytes([uint16]1).CopyTo($header, 22)
    [BitConverter]::GetBytes([uint32]$rate).CopyTo($header, 24); [BitConverter]::GetBytes([uint32]($rate * 2)).CopyTo($header, 28)
    [BitConverter]::GetBytes([uint16]2).CopyTo($header, 32); [BitConverter]::GetBytes([uint16]16).CopyTo($header, 34)
    [Text.Encoding]::ASCII.GetBytes('data').CopyTo($header, 36); [BitConverter]::GetBytes([uint32]$data.Length).CopyTo($header, 40)
    $file = [IO.File]::Create($path); $file.Write($header, 0, 44); $file.Write($data, 0, $data.Length); $file.Dispose()
    [math]::Round($data.Length / 2 / $rate, 1)
}
