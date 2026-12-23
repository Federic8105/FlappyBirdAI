/**
 * @author Federico Sabbatani
 */

package flappyBirdAI.controller;

import java.text.DecimalFormat;
import java.util.ArrayDeque;
import java.util.Deque;

public final class GameClock {
	
	// --- Costanti di Formattazione ---
	
	// Usa Locale di Default per il formato decimale
    private static final DecimalFormat TWO_DECIMALS = new DecimalFormat("0.00");
	
	// --- Costanti di Configurazione ---
    
    // Intervallo di polling per il thread di gioco quando è in pausa
    public static final int PAUSE_POLL_INTERVAL_MS = 150;
  	public static final int MAX_FPS = 60;
  	private static final long TARGET_FRAME_TIME_NS = 1_000_000_000L / MAX_FPS;
  	// Numero di frame da considerare per la media mobile
    private static final int FPS_SAMPLE_SIZE = 30;
    // Fattore di smoothing per la media pesata esponenziale (EMA)
    // Valori più alti danno più peso ai valori passati, rendendo la media più "smooth"
    // Valori più bassi danno più peso ai valori recenti, rendendo la media più reattiva
    private static final double FPS_SMOOTHING_FACTOR = 0.9;
    
    // --- Campi di Stato per FPS ---
    
    // Coda per memorizzare i tempi dei frame più recenti (in nanosecondi)
    private final Deque<Long> dequeFrameDurationsNs = new ArrayDeque<>(FPS_SAMPLE_SIZE);
    // Istante di inizio del frame corrente (ns) (0 = nessun frame precedente), Istante in cui deve finire il frame corrente (ns)
    private long frameStartTime = 0, nextFrameStartTime;
    private double smoothedFPS = 0;

    // --- Campi di Stato per Delta Time ---
    
    // Ultimo timestamp usato per dt (ns) usato come punto di riferimento per calcolare il delta time tra frame
    private long lastUpdateTime;
    // Permette slow-motion o fast-forward
    private double dtMultiplier = 1.0; 
    
    // --- Campi di Stato per LifeTime della Generazione Attuale ---
    
    // Tempo totale di vita della generazione attuale (s)
    private double genLifeTime = 0;
    
	// Nota: il cronometro, essendo sempre in esecuzione, tende a restare leggermente avanti rispetto al lifeTime di generazione (basato sul dt accumulato solo durante il loop),
	// perché il tempo speso tra una generazione e l'altra (prepareForNewGen, creazione bird/tubi, ...) non viene mai contato nel lifeTime

    // --- Campi di Stato per Cronometro Totale ---
    // Sessione: Tempo Trascorso dall'inizio del gioco/ultima ripresa del gioco fino alla pausa o al reset (ms)
    // Variabile volatile per garantire la visibilità tra thread sempre dei valori aggiornati senza sincronizzazione esplicita
    
    // Tempo accumulato dalle sessioni precedenti (ms)
    private volatile long totElapsedPastSessionsTime = 0; 
    // Timestamp di inizio sessione attuale (ms)
    private volatile long sessionStartTime;
    private volatile boolean isGameRunning = false;
    private final StringBuilder chronoBuilder = new StringBuilder(11);
    
    // --- Utility Statiche ---
    
    public static String roundAndFormatTwoDecimals(double value) {
        return TWO_DECIMALS.format(Math.round(value * 100) / 100.0);
    }
    
    // --- Gestione Frame ---
    
    public void setFrameStartTime() {
    	long lastFrameStartTime = frameStartTime;
    	frameStartTime = System.nanoTime();
    	
    	// 0 = nessun frame precedente (avvio o ripresa dalla pausa) quindi non registrare la durata del frame attuale perchè sarebbe anomala e falserebbe il calcolo degli FPS
        if (lastFrameStartTime != 0) {
            registerFrameDuration(frameStartTime - lastFrameStartTime);
        // In caso di ripresa dalla pausa o avvio del gioco
        } else {
        	// Resettare la scadenza del frame corrente perchè quella precedente non è più valida, quindi si riparte da adesso
        	nextFrameStartTime = frameStartTime;
        }
    }
    
    /*
     * Ritorna quanto dormire (ns) a fine frame per mantenere gli FPS target.
     *
     * Logica: "questo frame deve finire a un istante preciso, dormi fino a lì".
     * La scadenza avanza di un frame esatto alla volta, indipendentemente da quando il thread
     * si sveglia. Se Thread.sleep dorme troppo, lo sleep successivo risulta più corto
     * e il ritardo non si accumula.
     *
     * Un valore <= 0 significa che la scadenza è già passata e non si deve dormire.
     * Da chiamare una sola volta per frame, perché ogni chiamata fa avanzare la scadenza.
     */
    public long getSleepTime() {  
        long now = System.nanoTime();
        // Scadenza del frame corrente
        nextFrameStartTime += TARGET_FRAME_TIME_NS;
        // sleepTime misurato come differenza tra il tempo di scadenza del frame corrente e il tempo attuale
        long sleepTime = nextFrameStartTime - now;

        // Se il tempo di sleep indica un ritardo di oltre un frame
        // Si rinuncia al recupero del frame e si riparte da adesso
        if (sleepTime < -TARGET_FRAME_TIME_NS) {
        	nextFrameStartTime = now;
            sleepTime = 0;
        }
        return sleepTime;
	}
    
    private void registerFrameDuration(long frameDurationNs) {
        dequeFrameDurationsNs.addLast(frameDurationNs);
        
        // Mantenere solo gli ultimi FPS_SAMPLE_SIZE frame
        if (dequeFrameDurationsNs.size() > FPS_SAMPLE_SIZE) {
            dequeFrameDurationsNs.removeFirst();
        }
    }
    
    // --- Calcolo FPS ---
    
    // Calcolare gli FPS con media mobile sugli ultimi frame
    public int getAvgFPS() {
        if (dequeFrameDurationsNs.isEmpty()) {
            return 0;
        }
        
        long totFrameDurations = 0;
        for (long frameDuration : dequeFrameDurationsNs) {
        	totFrameDurations += frameDuration;
        }
        
        // Calcolare il tempo medio per frame in nanosecondi
        double avgFrameTimeNs = (double) totFrameDurations / dequeFrameDurationsNs.size();
        
        // Convertire in FPS (1 secondo = 1_000_000_000 nanosecondi)   
        return (int) Math.round(1_000_000_000.0 / avgFrameTimeNs);
    }
    
    // Calcolare gli FPS con media pesata esponenziale
    public int getEMAFPS() {
    	if (dequeFrameDurationsNs.isEmpty()) {
            return 0;
        }
        
        long lastFrameDuration = dequeFrameDurationsNs.getLast();
        double instantFPS = 1_000_000_000.0 / lastFrameDuration;
        
        // Formula EMA: smoothed = smoothed * alpha + instant * (1 - alpha)
        if (smoothedFPS != 0) {
        	smoothedFPS = smoothedFPS * FPS_SMOOTHING_FACTOR + instantFPS * (1 - FPS_SMOOTHING_FACTOR);
        } else {
        	// Prima inizializzazione
            smoothedFPS = instantFPS;
        }
        
        return (int) Math.round(smoothedFPS);
    }
   
    // Calcolare gli FPS attuali basati sull'ultimo frame
    public int getCurrentFPS() {    
         if (dequeFrameDurationsNs.isEmpty()) {
			return 0;
         }
         
         long lastFrameDuration = dequeFrameDurationsNs.getLast();
         
         // Convertire in FPS (1 secondo = 1_000_000_000 nanosecondi)
         return (int) Math.round(1_000_000_000.0 / lastFrameDuration);
    }
    
    // --- Gestione LifeTime della Generazione Attuale ---
    
    public void resetGenLifeTime() {
		genLifeTime = 0;
	}
    
    public double addGenLifeTime(double dt) {
		return genLifeTime += dt;
	}
    
    public double getGenLifeTime() {
    	return genLifeTime;
    }
    
    // --- Gestione Cronometro Totale ---

    // Avvio Clock
    public void start() {
    	totElapsedPastSessionsTime = 0;
        isGameRunning = true;
    }
    
    // Avvio Sessione
    public void startSession() {
		sessionStartTime = System.currentTimeMillis();
	}

    // Mettere in pausa il clock
    public void pause() {
        if (!isGameRunning) {
        	return;
        }
        
        // Accumulare il tempo della sessione corrente
        totElapsedPastSessionsTime += System.currentTimeMillis() - sessionStartTime;
        isGameRunning = false;
    }

    // Riprendere il clock
    public void resume() {
        if (isGameRunning) {
        	return;
        }
        
        // Riavviare il conteggio del tempo della sessione
        sessionStartTime = System.currentTimeMillis();
        // Resettare per evitare un salto di tempo anomalo quando il gioco riprende
        lastUpdateTime = System.nanoTime();
	    // Il prossimo frame non ha un precedente, la pausa non viene contata negli FPS e la scadenza riparte da capo
        frameStartTime = 0;
        isGameRunning = true;
    }
    
    // Reset Totale Clock e riavvio della sessione
    public void reset() {
    	totElapsedPastSessionsTime = 0;
    	resetGenLifeTime();
    	startSession();
    	setLastUpdateTimeNow();
    }
    
    // --- Getters Delta Time e Tempo Totale ---

    // Calcolare il delta time (s) dall'ultimo frame
    public double getDeltaTime() {
        if (!isGameRunning) {
        	return 0.0;
        }

        long now = System.nanoTime();
        double realDt = (now - lastUpdateTime) / 1e9;
        lastUpdateTime = now;
        
        // Limitare il dt massimo a 1/30 secondi per evitare salti di tempo anomali
        return Math.min(realDt, 1.0/30.0) * dtMultiplier;
    }

    // Ottenere il tempo totale di gioco in millisecondi
    public long getGameTimeElapsedMs() {  
        return totElapsedPastSessionsTime + (isGameRunning ? System.currentTimeMillis() - sessionStartTime : 0);
    }

    // Ritorna il tempo di gioco totale formattato come "HH:MM:SS.CS"
    public String getFormattedGameTimeElapsed() {
        long elapsedMs = getGameTimeElapsedMs();
        long totalSeconds = elapsedMs / 1000;
        long hours = totalSeconds / 3600;
        long minutes = (totalSeconds % 3600) / 60;
        long seconds = totalSeconds % 60;
        long centiseconds = (elapsedMs % 1000) / 10;

        chronoBuilder.setLength(0);

        if (hours < 10) {
        	chronoBuilder.append('0');
        }
        chronoBuilder.append(hours).append(':');

        if (minutes < 10) {
        	chronoBuilder.append('0');
        }
        chronoBuilder.append(minutes).append(':');

        if (seconds < 10) {
        	chronoBuilder.append('0');
        }
        chronoBuilder.append(seconds).append('.');

        if (centiseconds < 10) {
        	chronoBuilder.append('0');
        }
        chronoBuilder.append(centiseconds);

        return chronoBuilder.toString();
    }

    // --- Getters/Setters e Query di Stato ---
    
    public boolean isGameRunning() {
        return isGameRunning;
    }
    
    public void setDtMultiplier(double multiplier) {
        dtMultiplier = multiplier;
    }
    
    public void setLastUpdateTimeNow() {
		lastUpdateTime = System.nanoTime();
	}

}