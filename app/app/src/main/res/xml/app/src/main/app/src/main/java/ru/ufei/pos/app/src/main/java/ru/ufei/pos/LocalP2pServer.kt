                get("/app") {
                    val savedAppHtml = prefs.getString("cached_html_app", "") ?: ""
                    val html = if (savedAppHtml.isNotEmpty()) savedAppHtml else buildOfflineClientAppHtml()
                    call.respondText(html, ContentType.Text.Html.withCharset(Charsets.UTF_8))
                }

                get("/wp-json/ff-pos/v1/order-status") {
                    val id = call.request.queryParameters["id"]?.toIntOrNull() ?: 0
                    val all = getLocalOrdersJson()
                    var status = "new"
                    for (i in 0 until all.length()) {
                        val o = all.getJSONObject(i)
                        if (o.optInt("id") == id) {
                            status = o.optString("status", "new")
                            if (status == "new_online") status = "new"
                            break
                        }
                    }
                    call.respondText("{\"id\":$id,\"status\":\"$status\"}", ContentType.Application.Json)
                }
    private fun buildOfflineClientAppHtml(): String {
        return """
            <!DOCTYPE html>
            <html lang="ru">
            <head>
            <meta charset="UTF-8">
            <meta name="viewport" content="width=device-width,initial-scale=1,maximum-scale=1,user-scalable=no">
            <title>Меню кафе (Локальная сеть)</title>
            <style>
            body{margin:0;font-family:sans-serif;background:#14141f;color:#fff;padding:16px 16px 80px;}
            .card{background:#222232;border-radius:12px;padding:12px;margin-bottom:10px;display:flex;justify-content:space-between;align-items:center;}
            .btn{background:#28a745;color:#fff;border:none;border-radius:8px;padding:10px 14px;font-weight:bold;}
            .bar{position:fixed;bottom:0;left:0;right:0;background:#ff9800;color:#000;padding:14px;font-weight:bold;display:none;justify-content:space-between;}
            </style>
            </head>
            <body>
            <h2 style="margin-top:0;">🍔 Меню (Wi-Fi кафе)</h2>
            <div id="list">Загрузка меню...</div>
            <div class="bar" id="bar" onclick="sendOrder()">
                <span id="bQty">Корзина: 0</span>
                <span id="bSum">Оформить →</span>
            </div>
            <script>
            let cart = [];
            fetch('/wp-json/ff-pos/v1/menu').then(r=>r.json()).then(items=>{
                const box = document.getElementById('list');
                box.innerHTML = '';
                items.filter(p=>!p.in_stoplist).forEach(p=>{
                    const d = document.createElement('div');
                    d.className = 'card';
                    d.innerHTML = '<div><strong>'+p.name+'</strong><div style="color:#4cd964;">'+p.price+' ₽</div></div>';
                    const b = document.createElement('button');
                    b.className = 'btn';
                    b.textContent = '+ В заказ';
                    b.onclick = ()=>{ cart.push({id:p.id,product_id:p.id,name:p.name,price:p.price,qty:1}); upd(); };
                    d.appendChild(b);
                    box.appendChild(d);
                });
            });
            function upd(){
                const bar = document.getElementById('bar');
                bar.style.display = cart.length ? 'flex' : 'none';
                const sum = cart.reduce((s,i)=>s+i.price*i.qty,0);
                document.getElementById('bQty').textContent = 'Позиций: ' + cart.length;
                document.getElementById('bSum').textContent = 'Заказать ' + sum + ' ₽';
            }
            async function sendOrder(){
                const phone = prompt('Ваш номер телефона для связи:');
                if(!phone) return;
                const res = await fetch('/wp-json/ff-pos/v1/checkout',{
                    method:'POST',headers:{'Content-Type':'application/json'},
                    body:JSON.stringify({items:cart,customer_phone:phone,source:'app',payment_method:'online'})
                });
                const d = await res.json();
                if(d.ok){ alert('Заказ #' + d.order_id + ' отправлен на кухню!'); cart=[]; upd(); }
            }
            </script>
            </body>
            </html>
        """.trimIndent()
    }
