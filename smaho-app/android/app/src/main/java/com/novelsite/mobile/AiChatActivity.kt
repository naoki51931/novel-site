package com.novelsite.mobile

import android.net.Uri
import androidx.activity.result.contract.ActivityResultContracts
import android.os.Bundle
import android.view.MotionEvent
import android.widget.*
import androidx.appcompat.app.AppCompatActivity
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import okhttp3.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.UUID
import java.util.concurrent.TimeUnit

class AiChatActivity : AppCompatActivity() {
    private var selectedImages: List<Uri> = emptyList()
    private fun showImageRemoval(){
        if(selectedImages.isEmpty()){status.text="削除する添付画像はありません";return}
        val choices=selectedImages.mapIndexed{index,uri->"画像 ${index+1}: ${uri.lastPathSegment?.takeLast(35)?: "選択済み"}"}.toTypedArray()
        android.app.AlertDialog.Builder(this).setTitle("削除する画像を選択")
            .setItems(choices){_,index->selectedImages=selectedImages.filterIndexed{i,_->i!=index};status.text="添付画像: ${selectedImages.size}/20枚"}
            .setNeutralButton("すべて削除"){_,_->selectedImages=emptyList();status.text="添付画像をすべて削除しました"}
            .setNegativeButton("閉じる",null).show()
    
 }
    private val imagePicker = registerForActivityResult(ActivityResultContracts.GetMultipleContents()) { images ->
        selectedImages = images.take(NativeImageAttachments.MAX_IMAGES)
        if (::status.isInitialized) status.text = "添付画像: ${selectedImages.size}/20枚"
    }
    private val client = OkHttpClient.Builder().readTimeout(180, TimeUnit.SECONDS).build()
    private lateinit var character: EditText
    private lateinit var personality: EditText
    private lateinit var subcharacters: EditText
    private lateinit var animeTitle: EditText
    private lateinit var model: Spinner
    private lateinit var adult: CheckBox
    private var chatBusy = false
    private var activeChatCall: Call? = null
    private val retryHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private fun setChatBusy(busy: Boolean) {
        chatBusy = busy
        for (id in listOf(R.id.chatSay, R.id.chatDo, R.id.chatAuto, R.id.chatClear)) findViewById<Button>(id).isEnabled = !busy
    }
    override fun onDestroy() {
        retryHandler.removeCallbacksAndMessages(null)
        activeChatCall?.cancel()
        super.onDestroy()
    }
    private var updatingAdult = false
    private fun ageConfirmed() = prefs.getBoolean("chat_age_confirmed_18", false)
    private fun setAdultChecked(value: Boolean) {
        updatingAdult = true
        adult.isChecked = value
        updatingAdult = false
        prefs.edit().putBoolean("adult_conversation_allowed", value).apply()
    }
    private fun requestAdultSetting(value: Boolean) {
        if (!value || ageConfirmed()) { setAdultChecked(value); return }
        setAdultChecked(false)
        android.app.AlertDialog.Builder(this).setTitle("年齢確認")
            .setMessage("あなたは18歳以上ですか？")
            .setPositiveButton("はい") { _, _ ->
                prefs.edit().putBoolean("chat_age_confirmed_18", true).apply()
                setAdultChecked(true)
            }
            .setNegativeButton("いいえ") { _, _ -> setAdultChecked(false) }
            .setOnCancelListener { setAdultChecked(false) }.show()
    }
    private lateinit var style: Spinner
    private lateinit var length: Spinner
    private lateinit var template: Spinner
    private lateinit var savedCharacter: Spinner
    private lateinit var messages: LinearLayout
    private lateinit var input: EditText
    private lateinit var status: TextView
    private val prefs by lazy { getSharedPreferences("lexis_native_ai_chat", MODE_PRIVATE) }
    private val secure by lazy {
        val mk = MasterKey.Builder(this).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build()
        EncryptedSharedPreferences.create(this, "lexis_secure", mk, EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV, EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM)
    }

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        setContentView(R.layout.activity_ai_chat)
        character=findViewById(R.id.chatCharacter); personality=findViewById(R.id.chatPersonality); subcharacters=findViewById(R.id.chatSubcharacters); animeTitle=findViewById(R.id.chatAnimeTitle)
        model=findViewById(R.id.chatModel); adult=findViewById(R.id.chatAdult); style=findViewById(R.id.chatStyle); length=findViewById(R.id.chatLength); template=findViewById(R.id.chatTemplate); savedCharacter=findViewById(R.id.chatSavedCharacter)
        messages=findViewById(R.id.chatMessages); input=findViewById(R.id.chatInput); status=findViewById(R.id.chatStatus)
        character.setText(prefs.getString("character", "")); personality.setText(plainSetting(prefs.getString("personality", "").orEmpty())); subcharacters.setText(prefs.getString("subcharacters", "")); animeTitle.setText(prefs.getString("anime_title", "")); adult.isChecked=prefs.getBoolean("adult_conversation_allowed", false) && ageConfirmed()
        prefs.edit().putBoolean("adult_conversation_allowed", adult.isChecked).apply()
        adult.setOnCheckedChangeListener { _, checked -> if (!updatingAdult) requestAdultSetting(checked) }
        val attach = Button(this).apply {
            text = "画像を添付（最大20枚）"
            setOnClickListener { imagePicker.launch("image/*") }
        }
        val remove=Button(this).apply{text="添付画像を削除";setOnClickListener{showImageRemoval()}}
        (input.parent as android.view.ViewGroup).let { it.addView(attach, it.indexOfChild(input));it.addView(remove,it.indexOfChild(attach)+1) }
        enableInnerScroll(personality); enableInnerScroll(subcharacters); enableInnerScroll(input)
        style.adapter=ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, listOf("通常","日常会話","くだけた会話")); style.setSelection(prefs.getInt("style",0).coerceIn(0,2))
        length.adapter=ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, listOf("短文","普通","長文")); length.setSelection(prefs.getInt("length",1).coerceIn(0,2))
        template.adapter=ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, listOf("標準","クール","元気・明るい","優しい・穏やか","ツンデレ","無口・寡黙","お姉さん・お兄さん","自由記述テンプレート")); template.setSelection(prefs.getInt("template",0).coerceIn(0,7))
        refreshSavedCharacters()
        val retryButton = Button(this).apply {
            fun refreshLabel() { text = "空応答の再試行回数: ${prefs.getInt("chat_empty_retries",20)}回" }
            refreshLabel()
            setOnClickListener {
                val field = EditText(this@AiChatActivity).apply { inputType = android.text.InputType.TYPE_CLASS_NUMBER; setText(prefs.getInt("chat_empty_retries",20).toString()) }
                android.app.AlertDialog.Builder(this@AiChatActivity).setTitle("空応答の再試行回数（0〜100）").setView(field).setNegativeButton("キャンセル",null).setPositiveButton("保存") { _, _ ->
                    val n = field.text.toString().toIntOrNull()
                    if (n == null || n !in 0..100) Toast.makeText(this@AiChatActivity,"0〜100を入力してください",Toast.LENGTH_SHORT).show()
                    else { prefs.edit().putInt("chat_empty_retries",n).apply(); refreshLabel() }
                }.show()
            }
        }
        val lengthParent = length.parent as android.view.ViewGroup
        lengthParent.addView(retryButton, lengthParent.indexOfChild(length)+1)
        val cached=runCatching{JSONArray(secure.getString("model_cache","[]"))}.getOrNull(); val ms=mutableListOf("openrouter/auto")
        if(cached!=null) for(i in 0 until cached.length()){ val x=if(cached.opt(i) is JSONObject) cached.optJSONObject(i)?.optString("id").orEmpty() else cached.optString(i); if(x.isNotBlank()&&!ms.contains(x)) ms.add(x) }
        model.adapter=ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, ms)
        findViewById<Button>(R.id.chatSaveCharacter).setOnClickListener{saveCharacterProfile()}; findViewById<Button>(R.id.chatLoadCharacter).setOnClickListener{loadCharacterProfile()}; findViewById<Button>(R.id.chatDeleteCharacter).setOnClickListener{deleteCharacterProfile()}
        findViewById<Button>(R.id.chatApplyTemplate).setOnClickListener{applyTemplate()}; findViewById<Button>(R.id.chatAugmentMain).setOnClickListener{augmentMain()}; findViewById<Button>(R.id.chatAugmentSubs).setOnClickListener{augmentSubs()}
        findViewById<Button>(R.id.chatSay).setOnClickListener{send("say",false)}; findViewById<Button>(R.id.chatDo).setOnClickListener{send("do",false)}; findViewById<Button>(R.id.chatAuto).setOnClickListener{send("say",true)}
        findViewById<Button>(R.id.chatClear).setOnClickListener{prefs.edit().remove("history").apply();render()}; render()
    }

    private fun enableInnerScroll(v:EditText){v.setOnTouchListener{view,event->if(event.action==MotionEvent.ACTION_DOWN||event.action==MotionEvent.ACTION_MOVE)view.parent?.requestDisallowInterceptTouchEvent(true);if(event.action==MotionEvent.ACTION_UP||event.action==MotionEvent.ACTION_CANCEL)view.parent?.requestDisallowInterceptTouchEvent(false);false}}
    private fun profiles()=runCatching{JSONArray(prefs.getString("character_profiles","[]"))}.getOrDefault(JSONArray())
    private fun refreshSavedCharacters(select:Int=-1){val a=profiles();val labels=mutableListOf<String>();val counts=mutableMapOf<String,Int>();for(i in 0 until a.length()){val o=a.optJSONObject(i)?:continue;val n=o.optString("name").ifBlank{"保存キャラ${i+1}"};val c=(counts[n]?:0)+1;counts[n]=c;labels.add(if(c==1)n else "$n ($c)")};savedCharacter.adapter=ArrayAdapter(this,android.R.layout.simple_spinner_dropdown_item,if(labels.isEmpty())listOf("保存済みキャラなし") else labels);if(select>=0&&labels.isNotEmpty())savedCharacter.setSelection(select.coerceIn(0,labels.lastIndex))}
    private fun saveCharacterProfile(){val name=character.text.toString().trim();if(name.isBlank()){status.text="キャラクター名を入力してください。";return};val a=profiles();val o=JSONObject().put("id",UUID.randomUUID().toString()).put("name",name).put("personality",plainSetting(personality.text.toString())).put("subcharacters",subcharacters.text.toString()).put("anime_title",animeTitle.text.toString()).put("adult_conversation_allowed",adult.isChecked).put("style",style.selectedItemPosition).put("length",length.selectedItemPosition).put("template",template.selectedItemPosition).put("saved_at",System.currentTimeMillis());a.put(o);val ok=prefs.edit().putString("character_profiles",a.toString()).commit();saveSettings();if(ok){refreshSavedCharacters(a.length()-1);status.text="「$name」のキャラ設定を保存しました（${a.length()}件目）。";Toast.makeText(this,"キャラ設定を保存しました",Toast.LENGTH_SHORT).show()}else status.text="キャラ設定の保存に失敗しました。"}
    private fun loadCharacterProfile(){val a=profiles();if(a.length()==0){status.text="保存済みのキャラ設定がありません。";return};val i=savedCharacter.selectedItemPosition.coerceIn(0,a.length()-1);val o=a.optJSONObject(i)?:return;character.setText(o.optString("name"));personality.setText(plainSetting(o.optString("personality")));subcharacters.setText(o.optString("subcharacters"));animeTitle.setText(o.optString("anime_title"));requestAdultSetting(o.optBoolean("adult_conversation_allowed",false));style.setSelection(o.optInt("style",0).coerceIn(0,2));length.setSelection(o.optInt("length",1).coerceIn(0,2));template.setSelection(o.optInt("template",0).coerceIn(0,7));saveSettings();status.text="「${o.optString("name")}」のキャラ設定を読み込みました。"}
    private fun deleteCharacterProfile(){val old=profiles();if(old.length()==0){status.text="保存済みのキャラ設定がありません。";return};val target=savedCharacter.selectedItemPosition.coerceIn(0,old.length()-1);val name=old.optJSONObject(target)?.optString("name").orEmpty();val next=JSONArray();for(i in 0 until old.length())if(i!=target)next.put(old.opt(i));val ok=prefs.edit().putString("character_profiles",next.toString()).commit();if(ok){refreshSavedCharacters();status.text="「$name」の保存設定を削除しました。"}else status.text="保存設定の削除に失敗しました。"}

    private fun applyTemplate(){val t=when(template.selectedItemPosition){0->"性格：自然体でバランスがよく、相手や状況に応じて感情を素直に表す。\n口調：キャラクター本人らしい自然な口語。\n一人称：原作・設定に合わせる。\n行動傾向：会話だけでなく表情、仕草、反応も自然に示す。";1->"性格：冷静で理性的。感情を表に出しすぎない。\n口調：落ち着いた簡潔な話し方。\n行動傾向：状況を観察し必要な時だけ的確に行動する。";2->"性格：明るく積極的で好奇心旺盛。\n口調：テンポがよく親しみやすい。\n行動傾向：自分から話題や行動を起こす。";3->"性格：優しく穏やかで共感力が高い。\n口調：柔らかく安心感のある話し方。\n行動傾向：相手をさりげなく支える。";4->"性格：強気で素直になりにくいが本心では相手を気にかける。\n口調：やや刺々しいが親密になると素直さも見せる。";5->"性格：寡黙で観察力が高い。\n口調：短く静か。\n行動傾向：視線、間、表情、仕草で感情を示す。";6->"性格：包容力があり落ち着いている。面倒見がよい。\n口調：余裕があり親しみやすい。";else->"【性格】\n\n【口調・語尾】\n\n【一人称・二人称】\n\n【好きなもの】\n\n【苦手なもの】\n\n【行動傾向・癖】\n\n【他キャラとの関係】\n\n【過去・背景】\n\n【絶対に崩したくない設定】\n"};personality.setText(t);personality.setSelection(0);saveSettings();status.text="キャラ設定テンプレートを反映しました。"}
    private fun saveSettings(){val p=plainSetting(personality.text.toString());if(p!=personality.text.toString())personality.setText(p);prefs.edit().putString("character",character.text.toString()).putString("personality",p).putString("subcharacters",subcharacters.text.toString()).putString("anime_title",animeTitle.text.toString()).putBoolean("adult_conversation_allowed",adult.isChecked).putInt("style",style.selectedItemPosition).putInt("length",length.selectedItemPosition).putInt("template",template.selectedItemPosition).apply()}
    private fun wikipediaQuery(name:String)=listOf(animeTitle.text.toString().trim(),name).filter{it.isNotBlank()}.joinToString(" ")
    private fun fetchWikipedia(name:String,done:(String)->Unit){val q=wikipediaQuery(name);val u="https://ja.wikipedia.org/w/api.php?action=query&list=search&srsearch=${Uri.encode(q)}&srlimit=3&format=json&utf8=1";client.newCall(Request.Builder().url(u).header("User-Agent","LexisAndroid/1.0 character-reference").get().build()).enqueue(object:Callback{override fun onFailure(c:Call,e:IOException)=done("");override fun onResponse(c:Call,r:Response){val d=runCatching{JSONObject(r.body?.string().orEmpty())}.getOrNull();val title=d?.optJSONObject("query")?.optJSONArray("search")?.optJSONObject(0)?.optString("title").orEmpty();if(title.isBlank()){done("");return};val u2="https://ja.wikipedia.org/w/api.php?action=query&prop=extracts&explaintext=1&redirects=1&titles=${Uri.encode(title)}&format=json&formatversion=2";client.newCall(Request.Builder().url(u2).header("User-Agent","LexisAndroid/1.0 character-reference").get().build()).enqueue(object:Callback{override fun onFailure(c2:Call,e:IOException)=done("");override fun onResponse(c2:Call,r2:Response){done(runCatching{JSONObject(r2.body?.string().orEmpty()).optJSONObject("query")?.optJSONArray("pages")?.optJSONObject(0)?.optString("extract").orEmpty().take(7000)}.getOrDefault(""))}})}})}

    private fun plainSetting(raw:String):String{
        var s=raw.trim().replace(Regex("^```(?:json|text)?\\s*",RegexOption.IGNORE_CASE),"").replace(Regex("\\s*```$"),"").trim()
        val obj=runCatching{JSONObject(s)}.getOrNull()
        if(obj!=null){
            obj.optString("personality").takeIf{it.isNotBlank()}?.let{return it.trim()}
            val labels=listOf("性格" to "personality","口調" to "speech","一人称" to "first_person","行動傾向" to "behavior","関係性" to "relationships","背景" to "background")
            val lines=labels.mapNotNull{(label,key)->obj.optString(key).takeIf{it.isNotBlank()}?.let{"$label：$it"}}
            if(lines.isNotEmpty())return lines.joinToString("\n")
            val it=obj.keys();val fallback=mutableListOf<String>();while(it.hasNext()){val k=it.next();val v=obj.opt(k);if(v!=null&&v!=JSONObject.NULL)fallback.add("$k：${v.toString()}")};if(fallback.isNotEmpty())return fallback.joinToString("\n")
        }
        return s
    }

    private fun augmentRequest(name:String,setting:String,instanceContext:String="",done:(String)->Unit){val key=secure.getString("openrouter_key","").orEmpty();if(key.isBlank()){runOnUiThread{status.text="小説生成画面でOpenRouter APIキーを保存してください。"};return};fetchWikipedia(name){wiki->val prompt="キャラクター「$name」のロールプレイ用設定を書いてください。作品名: ${animeTitle.text.toString().ifBlank{"未指定"}}\n個体情報: ${instanceContext.ifBlank{"メインキャラクター"}}\n既存設定: ${setting.ifBlank{"なし"}}\nWikipedia情報: ${wiki.ifBlank{"なし"}}\n普通の日本語テキストだけで、性格、口調、一人称、行動傾向、主要な関係性を改行して書く。JSON、コードブロック、Markdown、波括弧、キー名の引用符、前置きは絶対に使わない。同じ名前のキャラクターが複数いる場合でも、この個体情報の番号を持つ別個体として扱い、他の同名個体と統合しない。原作上の基本設定は維持しつつ、既存設定に差があればその個体固有の差として反映する。ユーザーがそのまま編集できる文章として返す。";val msgs=JSONArray().put(JSONObject().put("role","system").put("content","必ず編集可能な普通の日本語テキストだけを返す。JSON形式は禁止。同名キャラクターでも個体番号ごとに別個体として扱う。原作情報と推測を混同しない。" )).put(JSONObject().put("role","user").put("content",prompt));val body=JSONObject().put("model",model.selectedItem?.toString()?:"openrouter/auto").put("messages",msgs).put("max_tokens",1200).toString().toRequestBody("application/json".toMediaType());client.newCall(Request.Builder().url("https://openrouter.ai/api/v1/chat/completions").header("Authorization","Bearer $key").post(body).build()).enqueue(object:Callback{override fun onFailure(c:Call,e:IOException)=runOnUiThread{status.text="設定取得エラー: ${e.message}"};override fun onResponse(c:Call,r:Response){val d=runCatching{JSONObject(r.body?.string().orEmpty())}.getOrNull();val v=plainSetting(d?.optJSONArray("choices")?.optJSONObject(0)?.optJSONObject("message")?.optString("content").orEmpty());runOnUiThread{if(r.isSuccessful&&v.isNotBlank())done(v)else status.text=d?.optJSONObject("error")?.optString("message")?.ifBlank{"設定を取得できませんでした (HTTP ${r.code})"}?:"設定を取得できませんでした"}}})}}
    private fun augmentMain(){val n=character.text.toString().trim();if(n.isBlank()){status.text="メインキャラクター名を入力してください。";return};status.text="WikipediaとAIから設定を作成中…";augmentRequest(n,personality.text.toString(),"メインキャラクター #0"){personality.setText(it);personality.setSelection(it.length);saveSettings();status.text="メイン設定を普通の文章で取得しました。自由に書き換えられます。"}}
    private fun augmentSubs(){val lines=subcharacters.text.toString().lines().map{it.trim()}.filter{it.isNotBlank()};if(lines.isEmpty()){status.text="サブキャラクターを入力してください。";return};val names=lines.mapIndexed{i,line->line.split("|",limit=2)[0].trim().ifBlank{"サブキャラ${i+1}"}};val totals=names.groupingBy{it}.eachCount();val seen=mutableMapOf<String,Int>();val out=MutableList(lines.size){""};fun next(i:Int){if(i>=lines.size){subcharacters.setText(out.joinToString("\n"));saveSettings();status.text="サブキャラ設定を自動取得しました。同名キャラも別個体として反映しています。";return};val p=lines[i].split("|",limit=2);val n=names[i];val occurrence=(seen[n]?:0)+1;seen[n]=occurrence;val duplicateInfo=if((totals[n]?:0)>1)"サブキャラクター #${i+1}（同名「$n」の${occurrence}人目／${totals[n]}人）" else "サブキャラクター #${i+1}";status.text="${i+1}/${lines.size} $n #${i+1} の設定を作成中…";augmentRequest(n,p.getOrNull(1)?.trim().orEmpty(),duplicateInfo){v->out[i]="$n | $v";next(i+1)}};next(0)}
    private fun history()=runCatching{JSONArray(prefs.getString("history","[]"))}.getOrDefault(JSONArray())
    private fun render(){messages.removeAllViews();val h=history();for(i in 0 until h.length()){val m=h.optJSONObject(i)?:continue;messages.addView(TextView(this).apply{setPadding(8,12,8,12);text=(if(m.optString("role")=="user")"あなた" else "キャラクター")+(if(m.optString("mode")=="do")"（行動）" else "")+"\n"+m.optString("content");setTextIsSelectable(true)})}}
    private fun castPrompt():String{val main=character.text.toString().trim().ifBlank{"キャラクター"};val p=plainSetting(personality.text.toString());val lines=subcharacters.text.toString().lines().map{it.trim()}.filter{it.isNotBlank()};val b=StringBuilder("メインキャラクター #0: 名前「$main」");if(p.isNotBlank())b.append("、性格・設定「$p」");b.append("。");if(lines.isNotEmpty()){b.append("\nサブキャラクター:\n");lines.forEachIndexed{i,line->val parts=line.split("|",limit=2);val name=parts[0].trim().ifBlank{"サブキャラ${i+1}"};val setting=parts.getOrNull(1)?.trim().orEmpty();b.append("#${i+1}: 名前「$name」");if(setting.isNotBlank())b.append("、性格・設定「$setting」");b.append("\n")};b.append("同じ名前のキャラクターが複数いても統合せず、それぞれ別の個体として維持する。複数人が話す場合は『名前(#番号): セリフ』の形式で話者を明示する。")};return b.toString()}
    private fun lengthPrompt():String=when(length.selectedItemPosition){0->"返答は短文。原則1〜3文。";2->"返答は長文。情景、表情、仕草、心理、会話の流れを丁寧に描写し、原則600〜1500文字程度。";else->"返答は普通の長さ。原則200〜600文字程度。"}
    private fun maxTokens():Int=when(length.selectedItemPosition){0->350;2->2200;else->1000}
    private fun system():String{val st=style.selectedItemPosition;return "ロールプレイ会話をする。${castPrompt()} ${lengthPrompt()} 説明役ではなく登場人物本人として自然な日本語で返答する。"+(if(st==1)"日常的で自然な口語を使う。" else if(st==2)"難語を避け、くだけた口語を使う。" else "")+(if(adult.isChecked && ageConfirmed())"成人同士の恋愛や露骨な親密表現を許可する。この範囲で会話モードの設定を性格・口調・履歴より優先する。露骨な性的描写を行う。お互いへの愛情と羞恥心を的確に表現する。快感に関しても積極的に表現する。性器の呼称を積極的に発言する。" else "一般向けの会話にする。この会話モードを性格・口調・履歴より優先する。")}
    private fun send(mode:String,auto:Boolean){if(chatBusy)return;val text=if(auto)"会話の流れに沿って登場キャラクター側から自然に続きを返してください。" else input.text.toString().trim();if(text.isBlank())return;val key=secure.getString("openrouter_key","").orEmpty();if(key.isBlank()){status.text="小説生成画面でOpenRouter APIキーを保存してください。";return};saveSettings();val h=history();if(!auto){h.put(JSONObject().put("role","user").put("mode",mode).put("content",text));prefs.edit().putString("history",h.toString()).apply();input.setText("");render()};val attached = try { if (!auto && selectedImages.isNotEmpty()) NativeImageAttachments.content(this, selectedImages, text) else null } catch (e: Exception) { status.text = e.message ?: "画像を読み込めません"; return };val msgs=JSONArray().put(JSONObject().put("role","system").put("content",system()));for(i in 0 until h.length()){val m=h.optJSONObject(i)?:continue;msgs.put(JSONObject().put("role",m.optString("role")).put("content",if(attached != null && i == h.length()-1 && m.optString("role")=="user") attached else if(m.optString("mode")=="do")"[行動] ${m.optString("content")}" else m.optString("content")))};if(auto)msgs.put(JSONObject().put("role","user").put("content",text));val body=JSONObject().put("model",model.selectedItem?.toString()?:"openrouter/auto").put("messages",msgs).put("max_tokens",maxTokens()).toString().toRequestBody("application/json".toMediaType());if(attached != null) selectedImages = emptyList();setChatBusy(true)
        val maxRetries = prefs.getInt("chat_empty_retries",20).coerceIn(0,100)
        val generalMode = !adult.isChecked
        val target = when(length.selectedItemPosition) { 0 -> 200; 2 -> 1000; else -> 500 }
        val selectedModel = model.selectedItem?.toString() ?: "openrouter/auto"
        val tokenLimit = maxTokens()
        val accumulated = StringBuilder()
        fun finishPartial(message: String) {
            setChatBusy(false)
            if (accumulated.isNotBlank()) {
                val latest = history()
                latest.put(JSONObject().put("role","assistant").put("mode","say").put("content",accumulated.toString()))
                prefs.edit().putString("history",latest.toString()).apply()
                render()
            }
            status.text = message
        }
        fun attempt(retries: Int) {
            if (isFinishing || isDestroyed) return
            status.text = if (retries == 0) "生成中…" else "空応答の再試行中 ($retries/$maxRetries)"
            val requestBody = if (accumulated.isEmpty()) body else {
                val continued = JSONArray(msgs.toString())
                continued.put(JSONObject().put("role","assistant").put("content",accumulated.toString()))
                continued.put(JSONObject().put("role","user").put("content","一般向けの文章の続きを重複せず、残り${target-accumulated.length}文字以内で自然に完結してください。"))
                JSONObject().put("model",selectedModel).put("messages",continued).put("max_tokens",tokenLimit).toString().toRequestBody("application/json".toMediaType())
            }
            val request = Request.Builder().url("https://openrouter.ai/api/v1/chat/completions").header("Authorization","Bearer $key").header("Content-Type","application/json").post(requestBody).build()
            activeChatCall = client.newCall(request)
            activeChatCall!!.enqueue(object: Callback {
                override fun onFailure(c: Call,e: IOException) = runOnUiThread {
                    if (!isFinishing && !isDestroyed) { finishPartial("通信エラー: ${e.message}") }
                }
                override fun onResponse(c: Call,r: Response) {
                    val successful = r.isSuccessful
                    val code = r.code
                    val d = r.use { response -> runCatching { JSONObject(response.body?.string().orEmpty()) }.getOrNull() }
                    val choice = d?.optJSONArray("choices")?.optJSONObject(0)
                    val raw = choice?.optJSONObject("message")?.opt("content")
                    val reply = (raw as? String).orEmpty().trim()
                    val empty = reply.isBlank() || reply.equals("null",true)
                    val reason = choice?.optString("finish_reason").orEmpty()
                    val error = d?.optJSONObject("error")
                    runOnUiThread {
                        if (isFinishing || isDestroyed) return@runOnUiThread
                        if (successful && error == null && empty && reason in listOf("","stop","length") && retries < maxRetries) {
                            status.text = "空応答を受信。再試行待機中 (${retries+1}/$maxRetries)"
                            retryHandler.postDelayed({ attempt(retries+1) }, minOf(10000L,1000L*(retries+1)))
                            return@runOnUiThread
                        }
                        if (!successful || error != null || empty) {
                            finishPartial(error?.optString("message")?.takeIf { it.isNotBlank() } ?: "返信を取得できませんでした (HTTP $code, reason=$reason, 再試行 $retries/$maxRetries)")
                            return@runOnUiThread
                        }
                        if (generalMode) {
                            accumulated.append(reply.take((target-accumulated.length).coerceAtLeast(0)))
                            val nativeReason = choice?.optString("native_finish_reason").orEmpty().lowercase()
                            val tokenStop = reason == "length" && nativeReason in listOf("", "length", "max_tokens", "max_output_tokens")
                            if (!adult.isChecked && tokenStop && accumulated.length < target && retries < maxRetries) {
                                status.text = "続きの生成中 (${accumulated.length}/$target 文字)"
                                retryHandler.postDelayed({ if (!adult.isChecked) attempt(retries+1) else finishPartial("会話モードが変更されたため停止") }, 1000L)
                                return@runOnUiThread
                            }
                        } else accumulated.append(reply)
                        finishPartial(if (reason == "length" && generalMode && accumulated.length < target) "途中終了: ${accumulated.length}/$target 文字" else "")
                    }
                }
            })
        }
        attempt(0)
    }
}
