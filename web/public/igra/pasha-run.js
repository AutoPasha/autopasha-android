/* ══════════════════════════════════════════════════════════════════════
   pasha-run.js — «Паша бежит»: игра, пока нет сети.

   Владелец 05.12: «когда интернета нет — игра какая-нибудь типа динозаврика,
   но с АвтоПашей». Паша (тот же персиковый кубик с антенной, что на иконке)
   скачет по дороге, перепрыгивает баги и дедлайны, не цепляет капчу в
   воздухе и собирает оранжевые карточки дел.

   Файл живёт без сети и без сборки, поэтому без зависимостей и импортов:
   · сайт: service worker держит его в кеше (public/sw.js), страница /offline
     подключает обычным <script>;
   · приложение Android: тот же файл лежит в APK (android/app/build.gradle,
     assets из web/public/igra) и встраивается в страницу «Нет связи».
   Игра ничего не шлёт и не хранит, кроме рекорда в localStorage.

   Физика идёт шагами по 1/120 с, сколько бы кадров ни рисовал экран: на
   телефоне с 120 Гц прыжок иначе выходил бы вдвое ниже.
   ══════════════════════════════════════════════════════════════════════ */
(function () {
  'use strict';

  var C = {
    void: '#141110',
    coal: '#221d1a',
    coal2: '#2c2622',
    line: 'rgba(255,255,255,.09)',
    hot: '#f07a2a',
    hotSoft: 'rgba(240,122,42,.28)',
    peach: '#f7d2b0',
    peachDark: '#e9b48b',
    eye: '#2a1d16',
    white: '#f6f1ea',
    dim: '#b3aaa0',
    bug: '#8fd07a',
    clock: '#f2c94c',
    captcha: '#8fb4ff',
  };
  var STEP = 1 / 120;
  var KEY = 'ap-pasha-run-best';

  function best() {
    try {
      return Number(localStorage.getItem(KEY)) || 0;
    } catch (e) {
      return 0;
    }
  }
  function saveBest(n) {
    try {
      localStorage.setItem(KEY, String(n));
    } catch (e) {
      /* приватный режим: рекорд живёт до перезагрузки */
    }
  }
  function rnd(a, b) {
    return a + Math.random() * (b - a);
  }
  function plural(n, one, few, many) {
    var m10 = n % 10, m100 = n % 100;
    if (m10 === 1 && m100 !== 11) return one;
    if (m10 >= 2 && m10 <= 4 && (m100 < 12 || m100 > 14)) return few;
    return many;
  }
  function rr(ctx, x, y, w, h, r) {
    ctx.beginPath();
    ctx.moveTo(x + r, y);
    ctx.arcTo(x + w, y, x + w, y + h, r);
    ctx.arcTo(x + w, y + h, x, y + h, r);
    ctx.arcTo(x, y + h, x, y, r);
    ctx.arcTo(x, y, x + w, y, r);
    ctx.closePath();
  }

  /**
   * Смонтировать игру в контейнер. Контейнер задаёт размер; игра берёт его
   * целиком и слушает касания и клавиши только у себя.
   * opts.onExit — по кнопке «в кабинет», когда сеть вернулась.
   */
  function mount(root, opts) {
    opts = opts || {};
    var canvas = document.createElement('canvas');
    canvas.setAttribute('role', 'img');
    canvas.setAttribute('aria-label', 'Игра «Паша бежит»: нажмите, чтобы прыгнуть');
    canvas.style.cssText = 'display:block;width:100%;height:100%;touch-action:manipulation;cursor:pointer;-webkit-tap-highlight-color:transparent';
    root.appendChild(canvas);
    var ctx = canvas.getContext('2d');

    var W = 0, H = 0, S = 48, k = 1, ground = 0, dpr = 1;
    var state = 'ready'; // ready | run | over
    var t = 0, acc = 0, last = 0, raf = 0, alive = true;
    var speed = 0, dist = 0, score = 0, record = best(), newRecord = false;
    var nextGap = 0, obstacles = [], cards = [], puffs = [], floaters = [];
    var online = navigator.onLine;
    var shake = 0;
    var p = { y: 0, vy: 0, ground: true, jumps: 0, holding: false, sx: 1, sy: 1, ant: 0, antV: 0, blink: 2, hit: 0 };
    var hills = [];

    function resize() {
      var r = root.getBoundingClientRect();
      W = Math.max(280, r.width);
      H = Math.max(240, r.height);
      dpr = Math.min(3, window.devicePixelRatio || 1);
      canvas.width = Math.round(W * dpr);
      canvas.height = Math.round(H * dpr);
      S = Math.max(34, Math.min(64, Math.min(H * 0.11, W * 0.12)));
      k = S / 48;
      ground = Math.round(H * 0.76);
      if (p.ground) p.y = ground - S;
      hills = [];
      for (var x = 0; x < W * 2 + 200; x += rnd(40, 90) * k) {
        var h = rnd(0.12, 0.34) * H;
        hills.push({ x: x, w: rnd(34, 70) * k, h: h, win: Math.random() < 0.7 });
      }
    }

    function reset() {
      speed = 330 * k;
      dist = 0;
      score = 0;
      newRecord = false;
      obstacles = [];
      cards = [];
      puffs = [];
      floaters = [];
      nextGap = W * 0.9;
      p.y = ground - S;
      p.vy = 0;
      p.ground = true;
      p.jumps = 0;
      p.hit = 0;
    }

    function gravity() {
      return 3000 * k;
    }
    function jumpV() {
      return Math.sqrt(2 * gravity() * 2.7 * S);
    }

    function press() {
      if (state === 'ready') {
        reset();
        state = 'run';
        jump();
        return;
      }
      if (state === 'over') {
        if (t - p.hit < 0.5) return; // не перезапускать случайным тем же касанием
        reset();
        state = 'run';
        return;
      }
      jump();
    }

    function jump() {
      p.holding = true;
      if (p.ground) {
        p.vy = -jumpV();
        p.ground = false;
        p.jumps = 1;
        p.sx = 0.82;
        p.sy = 1.2;
        p.antV -= 9;
        dust(3);
      } else if (p.jumps < 2) {
        // Второй прыжок в воздухе: антенна вспыхивает, это и есть подсказка,
        // что он бывает.
        p.vy = -jumpV() * 0.82;
        p.jumps = 2;
        p.antV -= 12;
        floaters.push({ x: W * 0.18 + S / 2, y: p.y, txt: '⚡', life: 0.6, c: C.hot });
      }
    }
    function release() {
      p.holding = false;
    }

    function dust(n) {
      for (var i = 0; i < n * 3; i++) {
        puffs.push({ x: W * 0.18 + rnd(0, S), y: ground, vx: rnd(-140, -40) * k, vy: rnd(-90, -20) * k, life: rnd(0.3, 0.6), r: rnd(2, 4.5) * k });
      }
    }

    function spawn() {
      var lvl = Math.min(1, dist / (9000 * k));
      var roll = Math.random();
      var x = W + 20;
      if (dist > 2600 * k && roll < 0.22 + lvl * 0.1) {
        // Капча висит на высоте прыжка: под ней проходят, а через неё — нет.
        var ch = S * 0.75;
        obstacles.push({ kind: 'captcha', x: x, w: S * 1.25, h: ch, y: ground - S * 1.55 - ch, bob: rnd(0, 6) });
      } else if (roll < 0.62) {
        obstacles.push({ kind: 'bug', x: x, w: S * 0.86, h: S * 0.6, y: ground - S * 0.6, leg: 0 });
        if (lvl > 0.45 && Math.random() < 0.3) {
          obstacles.push({ kind: 'bug', x: x + S * 0.95, w: S * 0.86, h: S * 0.6, y: ground - S * 0.6, leg: 1 });
        }
      } else {
        obstacles.push({ kind: 'clock', x: x, w: S * 0.8, h: S * 1.15, y: ground - S * 1.15 });
      }
      if (Math.random() < 0.75) {
        var n = Math.random() < 0.3 ? 3 : 1;
        var cy = ground - S * rnd(1.4, 3.1);
        for (var i = 0; i < n; i++) cards.push({ x: x + S * (2.2 + i * 0.9), y: cy - i * S * 0.25, got: false, spin: rnd(0, 6) });
      }
      var minGap = speed * 0.55 + S * 2.4;
      nextGap = rnd(minGap, minGap + S * (7 - lvl * 3));
    }

    function hit(a, b) {
      var pad = 0.18;
      return a.x + a.w * pad < b.x + b.w * (1 - pad) && a.x + a.w * (1 - pad) > b.x + b.w * pad && a.y + a.h * pad < b.y + b.h * (1 - pad) && a.y + a.h * (1 - pad) > b.y + b.h * pad;
    }

    function step(dt) {
      t += dt;
      // Антенна — пружина на инерции: отстаёт при прыжке и качается после.
      p.antV += (-p.ant * 140 - p.antV * 9 + p.vy * 0.004 / k) * dt;
      p.ant += p.antV * dt * 10;
      p.sx += (1 - p.sx) * Math.min(1, dt * 12);
      p.sy += (1 - p.sy) * Math.min(1, dt * 12);
      p.blink -= dt;
      if (p.blink < -0.12) p.blink = rnd(1.8, 4.5);

      for (var i = puffs.length - 1; i >= 0; i--) {
        var q = puffs[i];
        q.life -= dt;
        q.x += q.vx * dt;
        q.y += q.vy * dt;
        if (q.life <= 0) puffs.splice(i, 1);
      }
      for (i = floaters.length - 1; i >= 0; i--) {
        floaters[i].life -= dt;
        floaters[i].y -= 60 * k * dt;
        if (floaters[i].life <= 0) floaters.splice(i, 1);
      }
      if (shake > 0) shake = Math.max(0, shake - dt * 3);
      if (state !== 'run') {
        if (state === 'ready') p.y = ground - S - Math.abs(Math.sin(t * 3)) * S * 0.25;
        return;
      }

      speed = Math.min(840 * k, speed + 10 * k * dt);
      var dx = speed * dt;
      dist += dx;

      var g = gravity();
      // Отпустил палец рано — прыжок ниже: так управляют высотой без кнопок.
      if (!p.holding && p.vy < 0) g *= 2.4;
      p.vy += g * dt;
      p.y += p.vy * dt;
      if (p.y >= ground - S) {
        if (!p.ground) {
          p.sx = 1.22;
          p.sy = 0.8;
          p.antV += 6;
          dust(2);
        }
        p.y = ground - S;
        p.vy = 0;
        p.ground = true;
        p.jumps = 0;
      }

      nextGap -= dx;
      if (nextGap <= 0) spawn();

      var me = { x: W * 0.18, y: p.y, w: S, h: S };
      for (i = obstacles.length - 1; i >= 0; i--) {
        var o = obstacles[i];
        o.x -= dx;
        if (o.x + o.w < -20) {
          obstacles.splice(i, 1);
          continue;
        }
        if (hit(me, o)) {
          over(o.kind);
          return;
        }
      }
      for (i = cards.length - 1; i >= 0; i--) {
        var c = cards[i];
        c.x -= dx;
        c.spin += dt * 4;
        if (c.x < -30) {
          cards.splice(i, 1);
          continue;
        }
        if (!c.got && hit(me, { x: c.x - S * 0.3, y: c.y - S * 0.22, w: S * 0.6, h: S * 0.44 })) {
          c.got = true;
          cards.splice(i, 1);
          score += 1;
          p.antV -= 5;
          var txt = score % 10 === 0 ? '+' + score + ' ' + plural(score, 'дело', 'дела', 'дел') + '!' : '+1';
          floaters.push({ x: c.x, y: c.y, txt: txt, life: score % 10 === 0 ? 1.2 : 0.7, c: C.hot });
          if (score % 10 === 0 && navigator.vibrate) navigator.vibrate(12);
        }
      }
      for (i = 0; i < hills.length; i++) {
        hills[i].x -= dx * 0.22;
        if (hills[i].x + hills[i].w < 0) {
          var maxX = 0;
          for (var j = 0; j < hills.length; j++) maxX = Math.max(maxX, hills[j].x + hills[j].w);
          hills[i].x = maxX + rnd(8, 30) * k;
          hills[i].h = rnd(0.12, 0.34) * H;
        }
      }
    }

    var WHY = {
      bug: 'Баг поймал Пашу',
      clock: 'Дедлайн подкрался',
      captcha: 'Капча не пустила',
    };
    var why = '';

    function over(kind) {
      state = 'over';
      why = WHY[kind] || 'Упс';
      p.hit = t;
      shake = 1;
      if (navigator.vibrate) navigator.vibrate([20, 40, 30]);
      var total = score * 10 + Math.floor(dist / (40 * k));
      if (total > record) {
        record = total;
        newRecord = true;
        saveBest(record);
      }
    }

    function points() {
      return score * 10 + Math.floor(dist / (40 * k));
    }

    /* ── рисование ─────────────────────────────────────────────────── */

    function drawPasha(x, y) {
      var dead = state === 'over';
      var stretch = p.ground ? 1 : 1 + Math.max(-0.12, Math.min(0.14, -p.vy / (jumpV() * 6)));
      var sx = p.sx / Math.sqrt(stretch), sy = p.sy * stretch;
      var bob = state === 'run' && p.ground ? Math.abs(Math.sin(t * speed / (26 * k))) * S * 0.06 : 0;
      var cx = x + S / 2, base = y + S - bob;
      ctx.save();
      ctx.translate(cx, base);
      ctx.rotate(dead ? -0.35 : p.ground ? 0 : Math.max(-0.2, Math.min(0.2, p.vy / (jumpV() * 4))));
      ctx.scale(sx, sy);

      // оранжевая карточка за спиной — как на иконке приложения
      ctx.save();
      ctx.rotate(-0.22);
      rr(ctx, -S * 0.62, -S * 0.78, S * 1.02, S * 0.66, S * 0.14);
      ctx.fillStyle = C.hot;
      ctx.shadowColor = C.hotSoft;
      ctx.shadowBlur = 18 * k;
      ctx.fill();
      ctx.restore();

      // антенна на инерции
      var a = Math.max(-1.1, Math.min(1.1, p.ant));
      var tipX = Math.sin(a) * S * 0.42, tipY = -S - Math.cos(a) * S * 0.42;
      ctx.strokeStyle = C.peachDark;
      ctx.lineWidth = Math.max(2, S * 0.06);
      ctx.lineCap = 'round';
      ctx.beginPath();
      ctx.moveTo(0, -S * 0.98);
      ctx.quadraticCurveTo(tipX * 0.2, -S * 1.2, tipX, tipY);
      ctx.stroke();
      var glow = p.jumps === 2 ? 1 : 0.5 + 0.5 * Math.sin(t * 5);
      ctx.fillStyle = 'rgba(240,122,42,' + (0.18 + glow * 0.22) + ')';
      ctx.beginPath();
      ctx.arc(tipX, tipY, S * 0.2, 0, Math.PI * 2);
      ctx.fill();
      ctx.fillStyle = dead ? C.dim : C.hot;
      ctx.beginPath();
      ctx.arc(tipX, tipY, S * 0.1, 0, Math.PI * 2);
      ctx.fill();

      // тело
      var grd = ctx.createLinearGradient(0, -S, 0, 0);
      grd.addColorStop(0, '#fbe0c6');
      grd.addColorStop(1, C.peach);
      rr(ctx, -S / 2, -S, S, S, S * 0.26);
      ctx.fillStyle = grd;
      ctx.shadowColor = 'rgba(0,0,0,.35)';
      ctx.shadowBlur = 10 * k;
      ctx.shadowOffsetY = 4 * k;
      ctx.fill();
      ctx.shadowColor = 'transparent';
      // блик
      ctx.fillStyle = 'rgba(255,255,255,.35)';
      rr(ctx, -S * 0.36, -S * 0.9, S * 0.3, S * 0.1, S * 0.05);
      ctx.fill();

      // глаза
      var ey = -S * 0.5, ex = S * 0.17;
      ctx.fillStyle = C.eye;
      if (dead) {
        ctx.strokeStyle = C.eye;
        ctx.lineWidth = Math.max(2, S * 0.055);
        [-ex, ex].forEach(function (e) {
          ctx.beginPath();
          ctx.moveTo(e - S * 0.06, ey - S * 0.06);
          ctx.lineTo(e + S * 0.06, ey + S * 0.06);
          ctx.moveTo(e + S * 0.06, ey - S * 0.06);
          ctx.lineTo(e - S * 0.06, ey + S * 0.06);
          ctx.stroke();
        });
      } else {
        var eh = p.blink < 0 ? S * 0.03 : S * 0.16;
        var look = state === 'run' ? S * 0.03 : 0;
        [-ex, ex].forEach(function (e) {
          rr(ctx, e - S * 0.045 + look, ey - eh / 2, S * 0.09, eh, S * 0.045);
          ctx.fill();
        });
      }
      // румянец
      ctx.fillStyle = 'rgba(240,122,42,.22)';
      [-1, 1].forEach(function (s) {
        ctx.beginPath();
        ctx.ellipse(s * S * 0.3, -S * 0.3, S * 0.09, S * 0.05, 0, 0, Math.PI * 2);
        ctx.fill();
      });
      ctx.restore();

      // тень на земле
      var air = Math.max(0, ground - S - y) / (S * 3);
      ctx.fillStyle = 'rgba(0,0,0,' + (0.35 - air * 0.25) + ')';
      ctx.beginPath();
      ctx.ellipse(cx, ground + 3 * k, S * (0.5 - air * 0.2), S * 0.08, 0, 0, Math.PI * 2);
      ctx.fill();
    }

    function drawBug(o) {
      var cx = o.x + o.w / 2, cy = o.y + o.h * 0.6;
      var legs = Math.sin(t * 22 + o.leg) * S * 0.05;
      ctx.strokeStyle = C.bug;
      ctx.lineWidth = Math.max(1.5, S * 0.04);
      for (var i = -1; i <= 1; i++) {
        ctx.beginPath();
        ctx.moveTo(cx + i * o.w * 0.22, cy);
        ctx.lineTo(cx + i * o.w * 0.3 - S * 0.06, o.y + o.h + (i % 2 ? legs : -legs));
        ctx.stroke();
      }
      ctx.fillStyle = C.bug;
      ctx.beginPath();
      ctx.ellipse(cx, cy, o.w * 0.42, o.h * 0.42, 0, 0, Math.PI * 2);
      ctx.fill();
      ctx.fillStyle = '#5a9a4a';
      ctx.beginPath();
      ctx.moveTo(cx, cy - o.h * 0.42);
      ctx.lineTo(cx, cy + o.h * 0.42);
      ctx.strokeStyle = '#3f7434';
      ctx.stroke();
      ctx.beginPath();
      ctx.arc(cx - o.w * 0.42, cy - o.h * 0.05, o.h * 0.22, 0, Math.PI * 2);
      ctx.fill();
      ctx.fillStyle = C.void;
      ctx.beginPath();
      ctx.arc(cx - o.w * 0.48, cy - o.h * 0.1, o.h * 0.06, 0, Math.PI * 2);
      ctx.fill();
      // усики
      ctx.strokeStyle = C.bug;
      ctx.beginPath();
      ctx.moveTo(cx - o.w * 0.5, cy - o.h * 0.2);
      ctx.lineTo(cx - o.w * 0.66, cy - o.h * 0.62);
      ctx.stroke();
    }

    function drawClock(o) {
      var cx = o.x + o.w / 2, r = o.w * 0.48, cy = o.y + o.h - r;
      ctx.fillStyle = C.coal2;
      rr(ctx, cx - S * 0.05, o.y + S * 0.02, S * 0.1, o.h - r, S * 0.04);
      ctx.fill();
      ctx.fillStyle = C.clock;
      ctx.beginPath();
      ctx.arc(cx, cy, r, 0, Math.PI * 2);
      ctx.fill();
      ctx.fillStyle = C.void;
      ctx.beginPath();
      ctx.arc(cx, cy, r * 0.78, 0, Math.PI * 2);
      ctx.fill();
      ctx.strokeStyle = C.clock;
      ctx.lineWidth = Math.max(2, S * 0.05);
      ctx.lineCap = 'round';
      var a = t * 6;
      ctx.beginPath();
      ctx.moveTo(cx, cy);
      ctx.lineTo(cx + Math.cos(a) * r * 0.6, cy + Math.sin(a) * r * 0.6);
      ctx.moveTo(cx, cy);
      ctx.lineTo(cx, cy - r * 0.45);
      ctx.stroke();
      // бубенцы будильника
      ctx.fillStyle = C.clock;
      [-1, 1].forEach(function (s) {
        ctx.beginPath();
        ctx.arc(cx + s * r * 0.7, cy - r * 0.85, r * 0.26, Math.PI, 0);
        ctx.fill();
      });
    }

    function drawCaptcha(o) {
      var y = o.y + Math.sin(t * 3 + o.bob) * S * 0.08;
      rr(ctx, o.x, y, o.w, o.h, S * 0.12);
      ctx.fillStyle = '#1d2433';
      ctx.fill();
      ctx.strokeStyle = C.captcha;
      ctx.lineWidth = Math.max(1.5, S * 0.04);
      ctx.stroke();
      var b = o.h * 0.42;
      rr(ctx, o.x + o.h * 0.22, y + (o.h - b) / 2, b, b, S * 0.04);
      ctx.stroke();
      ctx.fillStyle = C.captcha;
      ctx.font = '700 ' + Math.round(S * 0.22) + 'px Onest, system-ui, sans-serif';
      ctx.textBaseline = 'middle';
      ctx.fillText('не робот?', o.x + o.h * 0.22 + b + S * 0.12, y + o.h / 2 + 1);
    }

    function drawCard(c) {
      var w = S * 0.56 * Math.max(0.25, Math.abs(Math.cos(c.spin))), h = S * 0.4;
      ctx.save();
      ctx.translate(c.x, c.y + Math.sin(c.spin * 0.7) * S * 0.06);
      ctx.fillStyle = C.hotSoft;
      ctx.beginPath();
      ctx.arc(0, 0, S * 0.42, 0, Math.PI * 2);
      ctx.fill();
      rr(ctx, -w / 2, -h / 2, w, h, S * 0.08);
      ctx.fillStyle = C.hot;
      ctx.fill();
      if (w > S * 0.3) {
        ctx.strokeStyle = C.void;
        ctx.lineWidth = Math.max(1.5, S * 0.05);
        ctx.lineCap = 'round';
        ctx.beginPath();
        ctx.moveTo(-w * 0.2, 0);
        ctx.lineTo(-w * 0.04, h * 0.18);
        ctx.lineTo(w * 0.24, -h * 0.18);
        ctx.stroke();
      }
      ctx.restore();
    }

    function text(s, x, y, size, color, weight, align) {
      ctx.font = (weight || 700) + ' ' + Math.round(size) + 'px Onest, system-ui, sans-serif';
      ctx.fillStyle = color;
      ctx.textAlign = align || 'center';
      ctx.textBaseline = 'middle';
      ctx.fillText(s, x, y);
    }

    function draw() {
      ctx.setTransform(dpr, 0, 0, dpr, 0, 0);
      var sh = shake > 0 ? Math.sin(t * 90) * shake * 6 * k : 0;
      ctx.translate(sh, 0);
      ctx.fillStyle = C.void;
      ctx.fillRect(-10, 0, W + 20, H);

      // дальний город серверов: тёмные стойки с огоньками
      for (var i = 0; i < hills.length; i++) {
        var hl = hills[i];
        ctx.fillStyle = C.coal;
        rr(ctx, hl.x, ground - hl.h, hl.w, hl.h + 2, 6 * k);
        ctx.fill();
        if (hl.win) {
          for (var wy = ground - hl.h + 12 * k; wy < ground - 10 * k; wy += 16 * k) {
            var on = Math.sin(wy * 13.1 + hl.x * 0.01 + Math.floor(t * 1.5)) > 0.2;
            ctx.fillStyle = on ? 'rgba(240,122,42,.5)' : 'rgba(255,255,255,.06)';
            ctx.fillRect(hl.x + 8 * k, wy, 5 * k, 3 * k);
          }
        }
      }

      // дорога
      ctx.fillStyle = C.coal2;
      ctx.fillRect(-10, ground, W + 20, H - ground);
      ctx.strokeStyle = C.line;
      ctx.lineWidth = 2;
      ctx.beginPath();
      ctx.moveTo(-10, ground + 1);
      ctx.lineTo(W + 10, ground + 1);
      ctx.stroke();
      ctx.strokeStyle = 'rgba(255,255,255,.07)';
      var off = -(dist % (46 * k));
      for (var x = off; x < W; x += 46 * k) {
        ctx.beginPath();
        ctx.moveTo(x, ground + (H - ground) * 0.45);
        ctx.lineTo(x + 20 * k, ground + (H - ground) * 0.45);
        ctx.stroke();
      }

      for (i = 0; i < cards.length; i++) drawCard(cards[i]);
      for (i = 0; i < obstacles.length; i++) {
        var o = obstacles[i];
        if (o.kind === 'bug') drawBug(o);
        else if (o.kind === 'clock') drawClock(o);
        else drawCaptcha(o);
      }
      for (i = 0; i < puffs.length; i++) {
        var q = puffs[i];
        ctx.fillStyle = 'rgba(247,210,176,' + Math.max(0, q.life) * 0.6 + ')';
        ctx.beginPath();
        ctx.arc(q.x, q.y, q.r, 0, Math.PI * 2);
        ctx.fill();
      }
      drawPasha(W * 0.18, p.y);
      for (i = 0; i < floaters.length; i++) {
        var f = floaters[i];
        ctx.globalAlpha = Math.min(1, f.life * 2);
        text(f.txt, f.x, f.y, S * 0.36, f.c, 800);
        ctx.globalAlpha = 1;
      }
      ctx.setTransform(dpr, 0, 0, dpr, 0, 0);

      // табло
      var pad = Math.max(14, W * 0.04), top = Math.max(16, H * 0.07);
      text(String(points()).padStart(5, '0'), W - pad, top, S * 0.42, C.white, 800, 'right');
      text('рекорд ' + record, W - pad, top + S * 0.45, S * 0.26, C.dim, 600, 'right');
      if (score) text('дел ' + score, pad, top, S * 0.34, C.hot, 800, 'left');

      if (state === 'ready') {
        overlay('Сети нет, а Паша не скучает', 'Нажмите, чтобы бежать · ещё раз в воздухе — двойной прыжок');
      } else if (state === 'over') {
        overlay(
          why,
          (newRecord ? 'Новый рекорд! ' : '') + 'Дел закрыто: ' + score + ' · очков ' + points() + ' · нажмите, чтобы ещё раз',
        );
      }
    }

    /** Кегль, при котором строка влезает в ширину экрана с полями. */
    function fit(s, size, weight) {
      var room = W - 32;
      for (; size > 11; size -= 1) {
        ctx.font = weight + ' ' + Math.round(size) + 'px Onest, system-ui, sans-serif';
        if (ctx.measureText(s).width <= room) break;
      }
      return size;
    }

    function overlay(title, sub) {
      var y = H * 0.3;
      text(title, W / 2, y, fit(title, S * 0.56, 800), C.white, 800);
      var size = Math.min(S * 0.3, W / 26);
      var words = sub.split(' · ');
      for (var i = 0; i < words.length; i++) text(words[i], W / 2, y + S * 0.62 + i * size * 1.45, fit(words[i], size, 500), C.dim, 500);
    }

    function frame(now) {
      if (!alive) return;
      if (!last) last = now;
      var dt = Math.min(0.1, (now - last) / 1000);
      last = now;
      acc += dt;
      while (acc >= STEP) {
        step(STEP);
        acc -= STEP;
      }
      draw();
      raf = requestAnimationFrame(frame);
    }

    function onDown(e) {
      if (e.button && e.button !== 0) return;
      e.preventDefault();
      press();
    }
    function onKey(e) {
      if (e.repeat) return;
      if (e.code === 'Space' || e.code === 'ArrowUp' || e.code === 'KeyW' || e.code === 'Enter') {
        e.preventDefault();
        if (e.type === 'keydown') press();
        else release();
      }
    }
    function onVis() {
      // Ушёл с экрана — пауза, а не проигрыш за спиной.
      last = 0;
      acc = 0;
    }
    function onNet() {
      online = navigator.onLine;
      if (opts.onNetwork) opts.onNetwork(online);
    }

    canvas.addEventListener('pointerdown', onDown);
    window.addEventListener('pointerup', release);
    window.addEventListener('pointercancel', release);
    window.addEventListener('keydown', onKey);
    window.addEventListener('keyup', onKey);
    window.addEventListener('resize', resize);
    window.addEventListener('online', onNet);
    window.addEventListener('offline', onNet);
    document.addEventListener('visibilitychange', onVis);
    resize();
    reset();
    raf = requestAnimationFrame(frame);

    return {
      destroy: function () {
        alive = false;
        cancelAnimationFrame(raf);
        canvas.removeEventListener('pointerdown', onDown);
        window.removeEventListener('pointerup', release);
        window.removeEventListener('pointercancel', release);
        window.removeEventListener('keydown', onKey);
        window.removeEventListener('keyup', onKey);
        window.removeEventListener('resize', resize);
        window.removeEventListener('online', onNet);
        window.removeEventListener('offline', onNet);
        document.removeEventListener('visibilitychange', onVis);
        canvas.remove();
      },
      // для проверок: состояние без доступа к замыканию
      peek: function () {
        var near = null;
        for (var i = 0; i < obstacles.length; i++) {
          if (obstacles[i].x + obstacles[i].w > W * 0.18 && (!near || obstacles[i].x < near.x)) near = obstacles[i];
        }
        return {
          state: state, score: score, points: points(), record: record, speed: speed, size: S,
          y: p.y, ground: ground - S, me: W * 0.18,
          near: near && { kind: near.kind, x: near.x, w: near.w },
        };
      },
      press: press,
      release: release,
    };
  }

  window.PashaRun = { mount: mount };
})();
