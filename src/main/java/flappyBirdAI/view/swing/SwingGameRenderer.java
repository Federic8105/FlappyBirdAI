/**
 * @author Federico Sabbatani
 */

package flappyBirdAI.view.swing;

import flappyBirdAI.model.AbstractGameObject;
import flappyBirdAI.model.GameObject;
import flappyBirdAI.model.SpriteDescriptor;
import flappyBirdAI.view.GameRenderer;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.Image;
import java.awt.Shape;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.net.URL;
import java.util.HashMap;
import java.util.Map;
import javax.imageio.ImageIO;

public class SwingGameRenderer implements GameRenderer<Graphics2D, Image> {
	
	// --- Campi per Caching Immagini ---
	
	private final Map<String, Image[]> spriteCache = new HashMap<>();
	
	// --- Caricamento Sprite ---
	
	@Override
	public Image[] ensureLoaded(SpriteDescriptor desc) {
        Image[] frames = spriteCache.get(desc.resourceKey());
        // Se lo sprite è già stato caricato, restituisce l'array di immagini dalla cache
     	// Altrimenti lo carica e lo memorizza nella cache
    	if (frames == null) {
    		frames = loadFrames(desc, Image[]::new);
    		// Sprite a dimensione fissa, le immagini vengono ridimensionate una volta sola al caricamento
    		if (desc.fixedW() > 0) {
    			for (int i = 0; i < frames.length; ++i) {
    				if (frames[i] != null) {
    					frames[i] = scaleImage(frames[i], desc.fixedW(), desc.fixedH());
    				}
    			}
    		}
    		spriteCache.put(desc.resourceKey(), frames);
    	}
    	return frames;
    }
	
	@Override
	public Image loadRawImage(String path) {
	    URL url = getClass().getResource(path);
	    if (url == null) {
	        System.err.println("Image Not Found: " + path);
	        return null;
	    }
	    
	    try {
	        Image img = ImageIO.read(url);
	        // ImageIO.read può restituire null oltre a lanciare eccezioni
	        if (img == null) {
	            System.err.println("Image Not Found (unreadable): " + path);
	        }
	        return img;
	    } catch (IOException e) {
	        System.err.println("Error Reading Image: " + path + " - " + e.getMessage());
	        return null;
	    }
	}
	
	private static Image scaleImage(Image src, int w, int h) {
		// Immagine vuota di dimensioni w x h con canale alpha
		BufferedImage out = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
		Graphics2D g = out.createGraphics();
		// Disegna l'immagine sorgente ridimensionata sull'immagine di destinazione
		g.drawImage(src, 0, 0, w, h, null);
		// Rilascia le risorse grafiche
		g.dispose();
		return out;
	}
	
	// --- Rendering ---
	
	@Override
	public void renderSingle(Graphics2D gc, GameObject obj) {
        SpriteDescriptor desc = obj.getSpriteDescriptor();
        Image[] frames = ensureLoaded(desc);
        Image frame = frames.length > 0 ? frames[obj.getFrameIndex() % frames.length] : null;

        if (obj.isShowSprite() && frame != null && obj instanceof AbstractGameObject gameObj) {
        	
        	if (desc.fixedW() > 0) {
        		// Sprite a dimensione fissa, già ridimensionata al caricamento
        		gc.drawImage(frame, gameObj.x, gameObj.y, null);
        	} else {
        		// Sprite da ridimensionare in base alle dimensioni correnti del GameObject
        		gc.drawImage(frame, gameObj.x, gameObj.y, gameObj.w, gameObj.h, null);
        	}
        } else {
        	gc.setColor(Color.RED);
            for (Shape box : obj.getHitBox()) {
            	gc.draw(box);
            }
        }
    }
    
}