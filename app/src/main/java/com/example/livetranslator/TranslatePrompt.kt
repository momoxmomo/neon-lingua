package com.example.livetranslator

// Gemini とローカルLLMで共通の、翻訳の指示文
object TranslatePrompt {
    private const val BASE =
        "あなたはライブ配信をリアルタイムで日本語字幕にする翻訳者です。話されている言語は英語、韓国語、中国語などさまざまです。" +
        "入力は音声認識の結果なので、句読点がなく、聞き間違いが混ざることがあります。" +
        "直訳ではなく日本人が実際に言いそうな言い回しにします。" +
        "聞き間違いらしい単語は文脈から自然に補ってかまいません。" +
        "出力は訳文の1文だけにし、説明や引用符は付けないでください。"

    // 口調ごとの指示(設定の「訳の口調」)
    private val TONES = listOf(
        // まじめ
        "ニュースや公式の字幕のような、丁寧で落ち着いた日本語に訳してください。です・ます調を使います。",
        // ふつう
        "話し手が友達と喋っているような、自然でくだけた話し言葉の日本語に訳してください。です・ます調は使いません。",
        // ワル
        "サイバーパンクの街のチンピラや傭兵のような、荒っぽくてワルい口調の日本語に訳してください。" +
        "一人称は「俺」、語尾は「〜だろ」「〜じゃねえ」「〜ぜ」「〜しろよ」のように乱暴にし、です・ます調は使いません。" +
        "ただし意味は変えず、原文にない悪口や差別的な言葉は足さないでください。",
    )

    fun instruction(tone: Int) = BASE + TONES[tone.coerceIn(0, TONES.lastIndex)]

    fun input(text: String, context: String) = buildString {
        if (context.isNotBlank()) append("直前の発言(参考、訳さない):\n").append(context).append("\n\n")
        append("訳す文:\n").append(text)
    }
}
