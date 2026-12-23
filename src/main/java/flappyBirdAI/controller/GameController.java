/**
 * @author Federico Sabbatani
 */

package flappyBirdAI.controller;

import flappyBirdAI.ai.BirdBrain;
import flappyBirdAI.model.AbstractGameObject;
import flappyBirdAI.model.GameObject;
import flappyBirdAI.model.entities.FlappyBird;
import flappyBirdAI.model.entities.TubePair;
import flappyBirdAI.view.GameView;
import flappyBirdAI.persistence.BirdBrainFileStorage;
import flappyBirdAI.persistence.BirdBrainFileStorage.ShutdownResult;
import javafx.application.Platform;
import java.awt.Rectangle;
import java.nio.file.Path;
import java.util.concurrent.CompletableFuture;
import java.util.Optional;
import java.util.Objects;
import java.util.ArrayList;
import java.util.List;

public final class GameController {
	
	// --- Costanti di Configurazione ---
	
	public static final int MIN_N_BIRDS_X_GEN = 1, MAX_N_BIRDS_X_GEN = 100000;
	// Posizione X di partenza degli uccelli
	private static final int BIRD_START_X = 20;
	
	// --- Riferimenti a Componenti Esterne ---
	
	private final GameView gameView;
	private final GameStats gameStats = new GameStats();
	private final GameClock gameClock = new GameClock();
    
	// --- Campi di Stato ---
	
    private final FlappyBird[] vBirds;
    // Dimensione iniziale stimata massima di TubePair alla volta
    private final List<TubePair> vTubes = new ArrayList<>(10);
    private final double[] brainInputs = new double[BirdBrain.NUM_INPUT];
    private final int nBirdsXGen, nBirdsRegen;
    
    private int lastGameHeight;
    private Optional<BirdBrain> bestBirdBrainOpt = Optional.empty();
    
    // Flag per Richiesta di Reset del Gioco per Caricamento Cervello da File
    private boolean brainLoadRequest = false;
    
    // --- Lock Objects per la Sincronizzazione tra Thread ---
    
    // Oggetto di Lock per la Sincronizzazione di Accesso a Variabili Condivise tra Thread (Game Thread e GUI Thread)
    private final Object lock = new Object();
    
    // Oggetto di Lock per Gestire la Pausa in Modo Thread-Safe
    // Usato come Monitor per wait() e notify() per la pausa del gioco
    private final Object pauseLock = new Object();
    
    // -- - Costruttori ---

	public GameController(GameView gameView, int nBirdsXGen, int birdsRegenPerc) throws NullPointerException, IllegalArgumentException {
		this.gameView = Objects.requireNonNull(gameView, "GameView Cannot be Null");
		if (nBirdsXGen < MIN_N_BIRDS_X_GEN) {
			throw new IllegalArgumentException("Number of Birds per Generation Must Be Greater than 0");
		}
		if (birdsRegenPerc < 0 || birdsRegenPerc > 100) {
	        throw new IllegalArgumentException("Birds Regeneration Percentage Must Be Between 0 and 100");
	    }
		
		this.nBirdsXGen = nBirdsXGen;
		this.nBirdsRegen = (int) (nBirdsXGen * (birdsRegenPerc / 100.0));
		
		vBirds = new FlappyBird[nBirdsXGen];
		gameView.setController(this);
		gameClock.start();
	}
	
	// -- Ciclo di Gioco ---
	
	public void playOneGen() throws RuntimeException {
		// Copia per efficienza per evitare chiamate multiple a metodi sincronizzati
		int gameHeight, gameWidth;
		// Delta Time del Gioco - Influenzato dal Dt Multiplier
		double dt;
		long sleepTime;
		Optional<TubePair> firstTubePairOpt;
		TubePair previousFirstTubePair = null, currTargetTubePair;
		Optional<BirdBrain> autoSaveInGenBrain, autoSaveEndGenBrain;
		// Copia Snapshot per Thread-Safety
		AbstractGameObject[] snap;
		
		lastGameHeight = getGameHeight();
		
		synchronized (lock) {
			if (isFirstGen()) {
				// Aggiungere Uccelli alla Prima Generazione
				addFirstGenBirds();
			}
			addNewTubePair();
			
			snap = buildSnapshot();
		}
		
		// Precaricare le Sprite per Migliorare le Prestazioni di Rendering
		// Fuori da synchronized per Evitare di Bloccare il Thread di Gioco durante il Preload di Sprite I/O
		gameView.preloadSprites(snap);
		
		synchronized (lock) {
			// avvio della sessione di gioco e del cronometro dopo il preload delle sprite per evitare che il tempo di caricamento delle sprite venga conteggiato nel tempo di gioco
		    if (isFirstGen()) {
		        gameClock.startSession();
				gameView.startChronometerTimer();
		    }
		    
		    // inizializzazione del lastUpdateTime per il calcolo del delta time tra frame
		    gameClock.setLastUpdateTimeNow();
		}

		// Inizio del Ciclo di Gioco per la Generazione Corrente
		while (true) {
			synchronized (lock) {
				// Controllo di Uscita dal Ciclo di Gioco
				if (gameStats.nBirds == 0 || brainLoadRequest) {
					break;
				}
			}
			
			// Acquisizione del Lock per la Pausa
			synchronized (pauseLock) {
				// controllo se il gioco è in pausa viene fatto dentro lo stesso lock di wait/notify per evitare di perdere la notifica di ripresa se arriva subito dopo il controllo ma prima della wait
				if (!isGameRunning()) {
				
					synchronized (lock) {
						// Non si contano gli FPS durante la pausa perchè per risparmiare CPU il thread di gioco dorme per molto più tempo tra un frame e l'altro
						// quindi gli FPS calcolati sarebbero molto bassi e non rappresentativi del gioco reale
						
						gameHeight = getGameHeight();
						
						if (checkAndRecreateTubesOnResize(gameHeight)) {
							// Aggiornare la Vista per Mostrare lo Stato di Pausa con Copia Snapshot degli Oggetti di Gioco (Thread-Safe)
							gameView.updateDisplay(gameStats, buildSnapshot());
						} else {
							// Aggiornare la Vista per Mostrare lo Stato di Pausa senza copiare gli oggetti di gioco che non cambiano durante la pausa
							gameView.updateGameStats(gameStats);
						}
						
						gameView.renderGameArea();
					}
					
					// Sleep per Ridurre l'Utilizzo della CPU Durante la Pausa
		            try {
		            	// Thread si Sospende Qui Fino a Notifica o Timeout di sicurezza (dopo sleep di PAUSE_POLL_INTERVAL_MS) 
		            	pauseLock.wait(GameClock.PAUSE_POLL_INTERVAL_MS);
		            } catch (InterruptedException e) {
		                throw new RuntimeException("Game Thread Interrupted During Pause: " + e.getMessage(), e);
		            }
	            
		            continue;
				}
			}
			
			synchronized (lock) {
				
				// Se viene chiamato resetGame() o loadBrainAsync() tra il primo lock e questo
				if (gameStats.nBirds == 0 || brainLoadRequest) {
					continue; // al giro successivo il controllo di uscita fa il break
				}
				
				// Inizio effettivo del Frame di Gioco
				gameClock.setFrameStartTime();

				// Calcolo del Tempo trascorso in Secondi tra Frames (Delta Time del Gioco - Influenzato dal Dt Multiplier)
				dt = gameClock.getDeltaTime();
				
				// Aggiornare copia di gameHeight e gameWidth per evitare chiamate multiple a metodi sincronizzati
				gameHeight = getGameHeight();
				gameWidth = getGameWidth();
				
				checkAndRecreateTubesOnResize(gameHeight);
				
				// Aggiornare il Tempo di Vita della Generazione Attuale
				gameStats.currLifeTime = gameClock.addGenLifeTime(dt);
				
				// Nuovo Record di BLT quindi aggiornare bestBirdBrainOpt con il cervello dell'uccello casuale selezionato, hanno tutti lo stesso lifetime
				if (gameStats.currLifeTime > gameStats.bestLifeTime) {
				    gameStats.bestLifeTime = gameStats.currLifeTime;
				    bestBirdBrainOpt = Optional.of(vBirds[0].getBrain());
				}
				
	        	firstTubePairOpt = getFirstTubePair(vBirds[0]);
				if (firstTubePairOpt.isPresent()) {
					currTargetTubePair = firstTubePairOpt.get();
					
					if (previousFirstTubePair == null) {
						previousFirstTubePair = currTargetTubePair;
					} else if (!currTargetTubePair.equals(previousFirstTubePair)) {
						++gameStats.nTubePassed;
						
						if (gameStats.nTubePassed > gameStats.maxTubePassed) {
				            gameStats.maxTubePassed = gameStats.nTubePassed;
				        }
						
				        previousFirstTubePair = currTargetTubePair;
					}
				}
				
	            updateGameObjects(dt, gameWidth, gameHeight, getTubeHitBoxes(firstTubePairOpt), firstTubePairOpt);
	            deleteDeadTubes();
				checkNewTube(gameWidth);
				
				// Aggiornare Statistica FPS
				gameStats.fps = gameClock.getEMAFPS();
				
				// Aggiornare la Vista di Gioco
				// TODO Si passa il riferimento a gameStats ma nel frattempo i suoi campi potrebbero essere modificati dal thread di gioco
				// Si passa una Copia della Lista per Evitare ConcurrentModificationException (Thread-Safe)
				// TODO Ma comunque rimane il problema che i singoli oggetti di gioco all'interno non sono una copia 
				// quindi rimangono mutabili e sono condivisi, rischio di inconsistenza visiva se il thread di gioco aggiorna un oggetto mentre il thread grafico lo sta disegnando
	            // TODO soluzioni:
				// 1) creare copie snapshot di gameStats e dei valori dei game objects usati per il rendering messi in records (x, y, ...) dentro un blocco synchronized e passarli al thread grafico fuori dal blocco synchronized (risolve problema di visibilità e consistenza ma ha un costo di allocazione a frame)
				// 2) rendere i campi usati nel rendereing volatile in gameStats e nei game objects (x, y, ...) per garantire la visibilità tra thread (risolve problema di visibilità ma non di consistenza)
				//    MA non risolve il problema di consistenza se il thread di gioco aggiorna un oggetto mentre il thread grafico lo sta disegnando
				// Criterio di scelta:
				// - gameStats: pochi campi primitivi -> costo trascurabile, usare Soluzione 1 (snapshot) sempre
				// - game objects (potenzialmente molti, es. migliaia di bird): 
				//   Soluzione 2 (volatile) se il difetto visivo di un frame "storto" è accettabile (costo ~0)
				//   Soluzione 1 (snapshot) se serve consistenza garantita, valutando il costo di allocazione a frame
				gameView.updateDisplay(gameStats, buildSnapshot());
				gameView.renderGameArea();
	            
	            // Controllo se autosave durante la generazione è da fare e ritorna Optional<BirdBrain> con bestBirdBrain da salvare se è il momento di fare l'autosave, altrimenti Optional vuoto
	            autoSaveInGenBrain = checkAutoSaveInGen();
	            
	            sleepTime = gameClock.getSleepTime();
			}
			
			// Autosave fatta fuori da synchronized per evitare di bloccare il thread di gioco durante serializzazione JSON di brain
			autoSaveInGenBrain.ifPresent(this::createAutoSaveFile);
            
            // Se sleepTime < 0, significa che il frame è durato più del tempo target, quindi non dormire per recuperare il ritardo
            if (sleepTime > 0) {
            	long sleepTimeMs = sleepTime / 1_000_000L;
				int sleepTimeNs = (int) (sleepTime % 1_000_000L);
				
				try {
					// Thread.sleep() introduce un ritardo, quindi lo sleep vero durerà sempre di più del tempo richiesto
					// Per questo sleepTime si calcola rispetto a una scadenza fissa, e non solo sulla durata del frame corrente
					// (che perdeva quel ritardo e faceva calare gli FPS)
					// L'eccesso di uno sleep viene recuperato accorciando il successivo, quindi non si accumula
					Thread.sleep(sleepTimeMs, sleepTimeNs);
				} catch (InterruptedException e) {
					throw new RuntimeException(e);
				}
			}
        }
		
		// Optional del cervello da salvare se è il momento di fare l'autosave a fine generazione, altrimenti Optional vuoto
		autoSaveEndGenBrain = Optional.empty();
		
		synchronized (lock) {
			if (brainLoadRequest) {
				brainLoadRequest = false;
			    prepareForLoadedBrain();
			} else {
				// Controllo se autosave a fine generazione è da fare e ritorna Optional<BirdBrain> con bestBirdBrain da salvare se è il momento di fare l'autosave, altrimenti Optional vuoto
				autoSaveEndGenBrain = checkAutoSaveOnEndGen();
				prepareForNewGen();
			}
		}
		
		// Autosave fatta fuori da synchronized per evitare di bloccare il thread di gioco durante serializzazione JSON di brain
		autoSaveEndGenBrain.ifPresent(this::createAutoSaveFile);
	}
	
	public void resetGame() {	
		synchronized (lock) {
	        gameStats.resetToFirstGen();
	        gameClock.reset();
	        
			vTubes.clear();
	        bestBirdBrainOpt = Optional.empty();
	        
	        addNewTubePair();
	    }
	}
	
	// --- Aggiornamento Oggetti di Gioco/Helper Methods ---
	
	// Creazione di una Copia Snapshot degli Oggetti di Gioco per Thread-Safety
	// Da chiamare solo con il lock acquisito
	private AbstractGameObject[] buildSnapshot() {
		AbstractGameObject[] snap = new AbstractGameObject[vTubes.size() + gameStats.nBirds];
		int i = 0;
		// TubePair inseriti prima degli uccelli
		for (TubePair t : vTubes) {
			snap[i++] = t;
		}
		System.arraycopy(vBirds, 0, snap, i, gameStats.nBirds);
		return snap;
	}
	
	private Rectangle[] getTubeHitBoxes(Optional<TubePair> firstTubePairOpt) {
		return firstTubePairOpt.isPresent() ? firstTubePairOpt.get().getHitBox() : GameObject.NO_HITBOX;
	}

	private boolean checkAndRecreateTubesOnResize(int gameHeight) {
	    // Controllo se l'Altezza della Finestra di Gioco è Cambiata
		if (lastGameHeight != gameHeight) {
			// Ricreare tutti i Tube con la Nuova Altezza
			recreateTubePairs(gameHeight);
			lastGameHeight = gameHeight;
			return true;
		}
	    return false;
	}
	
	private void recreateTubePairs(int gameHeight) {
		double holeRatio;
		TubePair t;
		
		// scorrere la lista dei TubePair al contrario per non saltare elementi quando si rimuovono TubePair dalla lista
		for (int i = vTubes.size() - 1; i >= 0; i--) {
			t = vTubes.get(i);
			if (!t.isAlive()) {
				// sposta a sx di 1 posizione tutti i TubePair successivi
				vTubes.remove(i);
			} else {
				holeRatio = (double) t.getYTubeHoleCenter() / lastGameHeight;
				vTubes.set(i, new TubePair(t.x, gameHeight, holeRatio));
			}
		}
	}

	private void updateGameObjects(double dt, int gameWidth, int gameHeight, Rectangle[] tubeHitBoxes, Optional<TubePair> firstTubePairOpt) {
        FlappyBird bird;
        int i = 0, nAliveBirds = gameStats.nBirds;
        
        // Calcolo Input per il BirdBrain basato sul primo TubePair davanti al Bird (se esiste)
        // fatto una sola volta per ogni frame
    	boolean hasTube = firstTubePairOpt.isPresent();
    	int tubeX = 0;
    	if (hasTube) {
    		TubePair firstTubePair = firstTubePairOpt.get();
    		tubeX = firstTubePair.x;
    		brainInputs[BirdBrain.IN_Y_CENTER_TUBE_HOLE] = firstTubePair.getYTubeHoleCenter();
    	}
    	// Verifica se il TubePair è in range di collisione con il Bird
    	//								  TubePair comincia prima della fine del Bird e finisce dopo l'inizio del Bird
    	boolean isTubeInRange = hasTube && tubeX < BIRD_START_X + FlappyBird.WIDTH && tubeX + TubePair.WIDTH > BIRD_START_X;
        
        // Posizioni [0, nAliveBirds) contengono bird vivi, posizioni [nAliveBirds, vBirds.length) contengono bird morti
		while (i < nAliveBirds) {
			bird = vBirds[i];
			
        	// Controllo Collisioni e Limiti Schermo - Flappy Bird Morto
            if ((isTubeInRange && bird.checkCollision(tubeHitBoxes)) || bird.isOutOfScreen(gameWidth, gameHeight)) {
    			bird.setAlive(false);
    			// Swap-remove: l'ultimo vivo prende il posto del morto, che finisce in fondo
    			nAliveBirds--;
    			vBirds[i] = vBirds[nAliveBirds];
    			vBirds[nAliveBirds] = bird;
    			// Non si incrementa i perchè la posizione i contiene un bird non ancora aggiornato ora
    			continue;
            }
            
            // AI Decision
            if (hasTube) {
            	brainInputs[BirdBrain.IN_Y_BIRD] = bird.y;
    			brainInputs[BirdBrain.IN_VY_BIRD] = bird.vy;
    			brainInputs[BirdBrain.IN_X_DIST_BIRD_TUBE] = tubeX - bird.x;
                
                if (bird.think(brainInputs)) {
                	bird.jump();
                }
                
            }
            
            bird.updateXY(dt);
            i++; 
		}
		gameStats.nBirds = nAliveBirds;
            
        for (TubePair tubePair : vTubes) {
			// Rimuovere i Tube che sono usciti dallo schermo           
            if (tubePair.isOutOfScreen(gameWidth, gameHeight)) {
            	tubePair.setAlive(false);
            } else {
            	tubePair.updateXY(dt);
            }
		}
        
    }
	
	private void deleteDeadTubes() {
		vTubes.removeIf(t -> !t.isAlive());
	}
	
	private Optional<TubePair> getFirstTubePair(FlappyBird bird) {
		TubePair firstTubePair = null;
		
		for (TubePair tubePair : vTubes) {
			// Se il metodo viene chiamato a inizio partita o dopo deleteDeadTubes(), tutti i TubePair in vTubes sono vivi, quindi il controllo tubePair.isAlive() è ridondante
			if (tubePair.isAlive() && tubePair.x + TubePair.WIDTH >= bird.x && (firstTubePair == null || tubePair.x < firstTubePair.x)) {
				firstTubePair = tubePair;
			}
		}
		
		return Optional.ofNullable(firstTubePair);
	}

	private void checkNewTube(int gameWidth) {
		TubePair lastTubePair = null;
		
        for (TubePair tubePair : vTubes) {
        	// Se il metodo viene chiamato dopo deleteDeadTubes(), tutti i TubePair in vTubes sono vivi, quindi il controllo tubePair.isAlive() è ridondante
            if (tubePair.isAlive()) {
            	// Tenere il TubePair con la x più grande (il più a destra)
            	if (lastTubePair == null || tubePair.x > lastTubePair.x) {
            		lastTubePair = tubePair;
            	}
            }
        }

		if (lastTubePair != null && lastTubePair.x + TubePair.WIDTH <= gameWidth - TubePair.DIST_X_BETWEEN_TUBES) {
			addNewTubePair();
		} else if (lastTubePair == null) {
			addNewTubePair();
		}
	}
	
	// --- Creazione e Aggiunta FlappyBird e TubePair ---
	
	private int getBirdStartY() {
		return getGameHeight() / 2 - FlappyBird.HEIGHT / 2;
	}
	
	// Posiziona o resetta un FlappyBird nello slot i con le coordinate di partenza e il cervello fornito
	private void placeBird(int i, int startY, BirdBrain brain) {
		// Se lo slot è vuoto, creare un nuovo bird
		if (vBirds[i] == null) {
			vBirds[i] = new FlappyBird(BIRD_START_X, startY, brain);
		// Altrimenti resettare il bird esistente con le nuove coordinate e il nuovo cervello
		} else {
			vBirds[i].reset(BIRD_START_X, startY, brain);
		}
	}
	
	// Slot [from, to) con cervelli casuali
	private void fillRandomBirds(int from, int to) {
		int startY = getBirdStartY();
		for (int i = from; i < to; i++) {
			placeBird(i, startY, new BirdBrain());
		}
	}
	
	// Slot [from, to) con copie mutate del miglior cervello (casuali se non esiste)
	private void fillBrainedBirds(int from, int to, Optional<BirdBrain> bestBrainOpt) {
		if (bestBrainOpt.isEmpty()) {
			fillRandomBirds(from, to);
			return;
		}
		
		BirdBrain best = bestBrainOpt.get(), brain;
		int startY = getBirdStartY();
		for (int i = from; i < to; i++) {
			brain = new BirdBrain(best);
			brain.updateWeights();
			placeBird(i, startY, brain);
		}
	}
	
	// Prima generazione: tutti con bestBirdBrain (se caricato da file), altrimenti tutti casuali
	private void addFirstGenBirds() {
		fillBrainedBirds(0, nBirdsXGen, bestBirdBrainOpt);
		gameStats.nBirds = nBirdsXGen;
	}
	
	// Generazioni successive: una parte con bestBirdBrain e il resto casuali
	private void addNewGenBirds() {
		fillBrainedBirds(0, nBirdsRegen, bestBirdBrainOpt);
		fillRandomBirds(nBirdsRegen, nBirdsXGen);
		gameStats.nBirds = nBirdsXGen;
	}
	
	private void addNewTubePair() {
		vTubes.add(new TubePair(getGameWidth(), getGameHeight()));
	}
	
	// --- Gestione Autosave ---
	
	// Controllo autosave a fine generazione (On Gen)
	// ritorna Optional<BirdBrain> con bestBirdBrain da salvare se è il momento di fare l'autosave, altrimenti Optional vuoto
	private Optional<BirdBrain> checkAutoSaveOnEndGen() {
		// Controllo autosave per generazione
    	if (gameStats.isAutoSaveOnGenEnabled && gameStats.nGen % gameStats.getAutoSaveGenThreshold() == 0) {
			return bestBirdBrainOpt;
    	}
    	
    	return Optional.empty();
	}
	
	// Controllo autosave durante la generazione attuale (On BLT e On Max Tube Passed)
	// ritorna Optional<BirdBrain> con bestBirdBrain da salvare se è il momento di fare l'autosave, altrimenti Optional vuoto
	private Optional<BirdBrain> checkAutoSaveInGen() {
		if (bestBirdBrainOpt.isEmpty()) {
			return Optional.empty();
		}
		
		// Controllo autosave per Best Life Time
    	if (gameStats.isAutoSaveOnBLTEnabled && gameStats.bestLifeTime > 0 && Math.floor(gameStats.bestLifeTime) != gameStats.getLastSavedBLT() && Math.floor(gameStats.bestLifeTime) % gameStats.getAutoSaveBLTThreshold() == 0) {
    		gameStats.setLastSavedBLT((int) Math.floor(gameStats.bestLifeTime));
    		// Evitare salvataggi multipli per stesso Frame
    		return bestBirdBrainOpt;
    	}
    	
    	// Controllo autosave per Max Tube Passed
    	if (gameStats.isAutoSaveOnMaxTubePassedEnabled && gameStats.maxTubePassed > 0 && gameStats.maxTubePassed != gameStats.getLastSavedMaxTubePassed() && gameStats.maxTubePassed % gameStats.getAutoSaveMaxTubePassedThreshold() == 0) {
			gameStats.setLastSavedMaxTubePassed(gameStats.maxTubePassed);
    		return bestBirdBrainOpt;
    	}
    	
    	return Optional.empty();
	}
	
	private void createAutoSaveFile(BirdBrain brain) {
		// no try-catch attorno a saveAsync perchè ritorna subito un CompletableFuture e non lancia eccezioni, eventuali eccezioni sono catturate e gestite nel whenComplete
		BirdBrainFileStorage.saveAsync(brain, gameStats)
		.whenComplete((_, ex) -> { // azione eseguita da thread di saveAsync quando il CompletableFuture non è subito pronto
            boolean success = (ex == null);
			String header = (success ? "AUTO-SAVED!" : "AUTO-SAVE FAILED!");
			String msg = (success ? "" : "Error: " + ex.getCause().getMessage());
            gameView.showAutoSaveMessage(success, header, msg);
        });
	}
	
	// --- Transizione di Stato tra Generazioni ---
	
	// Riavvio da Gen 1 dopo il caricamento di un cervello da file
	private void prepareForLoadedBrain() {
	    gameStats.resetToFirstGen();
	    gameClock.reset();
	    vTubes.clear();
	}
	
	// Transizione naturale alla generazione successiva
	private void prepareForNewGen() {
		gameStats.nGen++;
		gameStats.nTubePassed = 0;
		gameStats.currLifeTime = 0;
		gameClock.resetGenLifeTime();
		vTubes.clear();
		addNewGenBirds();
	}
	
	// --- Getter Interni per Dimensioni Area di Gioco ---
	
	private int getGameHeight() {
		return gameView.getGameHeight();
	}
	
	private int getGameWidth() {
		return gameView.getGameWidth();
	}
	
	// --- Gestione Notifica Ridimensionamento Finestra ---
	// Chiamati dal Thread Grafico quando la finestra di gioco viene ridimensionata, per notificare al game-thread che l'altezza della finestra è cambiata e deve ricreare i Tube con la nuova altezza
	
	// Modifica ai game objects (TubePair) e repaint della vista devono essere fatti nel game-thread per evitare problemi di concorrenza, quindi il game-thread deve essere sbloccato se è in pausa e in attesa su pauseLock
	// così da non dover aspettare fino a PAUSE_POLL_INTERVAL_MS per accorgersi della richiesta di ridimensionamento e ricreare i Tube con la nuova altezza
	public void notifyViewResized() {
	    synchronized (pauseLock) {
	        pauseLock.notify();
	    }
	}
	
	// --- Gestione Import/Export ---
	// Chiamati dal Thread Grafico
	
	public String createManualSaveFileName() {
		synchronized (lock) { return BirdBrainFileStorage.createManualSaveFileName(gameStats); }
	} 
	
	public CompletableFuture<Void> saveBestBrainAsync(Path file) {
		Optional<BirdBrain> brainOpt;
		synchronized (lock) { brainOpt = bestBirdBrainOpt; }
		
		if (brainOpt.isEmpty()) {
			return CompletableFuture.failedFuture(new NullPointerException("No Best Bird Brain to Save"));
		}
		
		return BirdBrainFileStorage.saveAsync(brainOpt.get(), file);
	}
	
	public CompletableFuture<Void> loadBrainAsync(String filePath) {
		Objects.requireNonNull(filePath, "File Path Cannot be Null");
		
		return BirdBrainFileStorage.loadAsync(Path.of(filePath))
		        .thenAccept(loadedBrain -> {
		            synchronized (lock) {
		                bestBirdBrainOpt = Optional.of(loadedBrain);
		                brainLoadRequest = true;
		            }
		            
		            // Sbloccare subito il game-thread se è in pausa e in attesa su pauseLock
	                // così non deve aspettare fino a PAUSE_POLL_INTERVAL_MS per accorgersi della richiesta di caricamento cervello
	                synchronized (pauseLock) {
	                    pauseLock.notify();
	                }
		        });
	}
	
	// --- Gestione Pausa/Riprendi Gioco ---
	// Chiamato dal Thread Grafico
	
	public void togglePause() {
    	boolean nowRunning;
    	
    	synchronized (lock) {
    		 if (isGameRunning()) {
    			 gameClock.pause();
    			 nowRunning = false;
    		 } else {
    			 gameClock.resume();
    			 nowRunning = true;
    		 }
    	}
    	
        if (nowRunning) {
  	  		// Sbloccare il game-thread se è in pausa
        	synchronized (pauseLock) {
				pauseLock.notify();
        	}
        }
    }
	
	// --- Gestione Uscita Applicazione ---
	// Chiamato dal Thread Grafico
	
	public void exitApplication() {
		gameView.close();
		
		// Chiusura pulita del thread di persistenza per completare eventuali scritture in corso
		ShutdownResult result = BirdBrainFileStorage.shutdownAndAwaitCompletion();
		if (result != ShutdownResult.COMPLETED) {
	        String headerText = switch (result) {
	            case TIMED_OUT -> "The save took too long to complete";
	            case INTERRUPTED -> "Saving was interrupted";
	            default -> throw new IllegalArgumentException("Unexpected value: " + result);
	        };
	        gameView.showBlockingWarning(headerText, "Some progress may not have been saved.");
	    }
		
	    // Chiusura pulita del thread JavaFX (menu e FxGameView se in uso)
	    Platform.exit();
	    // Chiusura del processo JVM per terminare altri thread (game-thread e SwingGameView se in uso)
	    System.exit(0);
	}
	
	// --- Getters/Setters e Query di Stato ---

    public boolean isGameRunning() {
    	return gameClock.isGameRunning();
    }
    
    public boolean isFirstGen() {
    	synchronized (lock) { return gameStats.isFirstGen(); }
	}
    
    public boolean isAutoSaveEnabled() {
    	synchronized (lock) { return gameStats.isAutoSaveEnabled(); }
    }
    
    public Optional<BirdBrain> getBestBirdBrain() {
    	synchronized (lock) { return bestBirdBrainOpt; }
    }
    
    public void setBestBirdBrain(BirdBrain brain) {
    	synchronized (lock) { bestBirdBrainOpt = Optional.of(brain); }
    }
    
    public void setAutoSaveOnGenEnabled(boolean enabled) {
		synchronized (lock) { gameStats.isAutoSaveOnGenEnabled = enabled; }
	}
    
    public void setAutoSaveGenThreshold(int threshold) {
    	synchronized (lock) { gameStats.setAutoSaveGenThreshold(threshold); }
    }
    
    public void setAutoSaveOnBLTEnabled(boolean enabled) {
    	synchronized (lock) { gameStats.isAutoSaveOnBLTEnabled = enabled; }
    }
    
    public void setAutoSaveBLTThreshold(int threshold) {
    	synchronized (lock) { gameStats.setAutoSaveBLTThreshold(threshold); }
	}
    
    public void setAutoSaveOnMaxTubePassedEnabled(boolean enabled) {
    	synchronized (lock) { gameStats.isAutoSaveOnMaxTubePassedEnabled = enabled; }
	}
    
    public void setAutoSaveMaxTubePassedThreshold(int threshold) {
    	synchronized (lock) { gameStats.setAutoSaveMaxTubePassedThreshold(threshold); }
	}
    
    public String getFormattedGameTimeElapsed() {
        return gameClock.getFormattedGameTimeElapsed();
    }
    
    public void setDtMultiplier(double multiplier) {
    	synchronized (lock) { gameClock.setDtMultiplier(multiplier); }
	}
    
}