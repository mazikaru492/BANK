package com.example.bank;
import java.util.*;
public final class StockEngineTest {
 static Map<String,Object> map(Object o){return (Map<String,Object>)o;} static long n(Object o){return ((Number)o).longValue();}
 static void check(boolean value){if(!value)throw new AssertionError();}
 static Map<String,Object> request(Map<String,Object> market){return new LinkedHashMap<>(Map.of("symbol","7203","side","buy","type","market","quantity",2L,"unit",1L,"expectedPrice",StockEngine.bookPrice(map(map(market.get("quotes")).get("7203")),true)));}
 static void rejects(Runnable r,int status){try{r.run();throw new AssertionError("accepted invalid request");}catch(StockEngine.StockException e){check(e.status==status);}}
 public static void main(String[] args){
  var market=StockEngine.createMarket(100000); check(map(market.get("quotes")).size()==100); check(n(market.get("tick"))==24);check(StockEngine.validMarket(market));check(StockEngine.validPortfolio(StockEngine.emptyPortfolio()));
  // Freeze the trading fixture while retaining randomly generated market coverage.
  var frozen=map(map(market.get("quotes")).get("7203"));for(String key:List.of("price","previousClose","open","high","low"))frozen.put(key,2800L);
  var corrupt=map(StockEngine.copy(market));map(corrupt.get("quotes")).remove("7203");check(!StockEngine.validMarket(corrupt));
  corrupt=map(StockEngine.copy(market));map(map(corrupt.get("quotes")).get("7203")).put("price",-1);check(!StockEngine.validMarket(corrupt));
  corrupt=map(StockEngine.copy(market));map(map(corrupt.get("quotes")).get("7203")).put("price",1000000L);map(map(corrupt.get("quotes")).get("7203")).put("high",1000000L);check(!StockEngine.validMarket(corrupt));
  var broken=StockEngine.emptyPortfolio();broken.put("realized",9007199254740992L);check(!StockEngine.validPortfolio(broken));check(!StockEngine.validMarket(null));check(!StockEngine.validPortfolio(null));
  String before=market.toString(); var advanced=StockEngine.advanceMarket(market,103000);check(n(advanced.get("tick"))==25);check(before.equals(market.toString()));
  var portfolio=StockEngine.emptyPortfolio(); var req=request(market);long price=n(req.get("expectedPrice"));
  var buy=StockEngine.operate(portfolio,market,20000,req,null,1);long cost=price*2+StockEngine.feeFor(price*2);check(n(buy.get("balance"))==20000-cost);check(map(portfolio.get("holdings")).isEmpty());
  check(StockEngine.validPortfolio(map(buy.get("state"))));
  var sell=request(market);sell.put("side","sell");sell.put("quantity",1L);sell.put("expectedPrice",StockEngine.bookPrice(map(map(market.get("quotes")).get("7203")),false));
  var sold=StockEngine.operate(map(buy.get("state")),market,n(buy.get("balance")),sell,null,2);check(n(map(map(map(sold.get("state")).get("holdings")).get("7203")).get("quantity"))==1);
  long bid=n(sell.get("expectedPrice"));check(n(map(sold.get("state")).get("realized"))==bid-StockEngine.feeFor(bid)-cost/2);
  var profitMarket=map(StockEngine.copy(market));map(map(profitMarket.get("quotes")).get("7203")).put("price",3200L);
  var profitable=request(profitMarket);profitable.put("side","sell");profitable.put("expectedPrice",StockEngine.bookPrice(map(map(profitMarket.get("quotes")).get("7203")),false));
  var allSold=StockEngine.operate(map(buy.get("state")),profitMarket,n(buy.get("balance")),profitable,null,2);check(n(allSold.get("balance"))==20000+n(map(allSold.get("state")).get("realized")));check(n(map(allSold.get("state")).get("realized"))>0);
  var reserveSell=request(market);reserveSell.put("type","limit");reserveSell.put("side","sell");reserveSell.put("limitPrice",price+20);var selling=StockEngine.operate(map(buy.get("state")),market,n(buy.get("balance")),reserveSell,null,2);check(StockEngine.reservedShares(map(selling.get("state")),"7203")==2);
  rejects(()->StockEngine.operate(map(selling.get("state")),market,n(selling.get("balance")),sell,null,2),409);
  var limit=request(market);limit.put("type","limit");limit.put("limitPrice",price-20);var pending=StockEngine.operate(portfolio,market,20000,limit,null,3);check(StockEngine.reservedCash(map(pending.get("state")))==(price-20)*2+StockEngine.feeFor((price-20)*2));
  var badOpenBudget=map(StockEngine.copy(pending.get("state")));map(((List<?>)badOpenBudget.get("orders")).get(0)).put("budget",1L);check(!StockEngine.validPortfolio(badOpenBudget));
  var badFilledBudget=map(StockEngine.copy(buy.get("state")));map(((List<?>)badFilledBudget.get("orders")).get(0)).put("budget",1L);check(!StockEngine.validPortfolio(badFilledBudget));
  var cancelled=StockEngine.operate(map(pending.get("state")),market,20000,null,(String)map(pending.get("order")).get("id"),4);check(StockEngine.reservedCash(map(cancelled.get("state")))==0);
  check(StockEngine.validPortfolio(map(cancelled.get("state"))));
  var later=map(StockEngine.copy(market));map(map(later.get("quotes")).get("7203")).put("price",price-30);var filled=StockEngine.operate(map(pending.get("state")),later,20000,null,null,4);check(((List<?>)filled.get("fills")).size()==1);check(StockEngine.reservedCash(map(filled.get("state")))==0);
  var reservedReq=request(market);reservedReq.put("quantity",6);rejects(()->StockEngine.operate(map(pending.get("state")),market,20000,reservedReq,null,4),409);
  var stale=request(market);stale.put("expectedPrice",1L);rejects(()->StockEngine.operate(portfolio,market,20000,stale,null,1),409);
  var lots=request(market);lots.put("unit",100);rejects(()->StockEngine.operate(portfolio,market,20000,lots,null,1),400);
  var limitQuote=map(StockEngine.copy(market));var quote=map(map(limitQuote.get("quotes")).get("7203"));quote.put("price",n(quote.get("previousClose"))+StockEngine.priceLimit(n(quote.get("previousClose"))));check(StockEngine.bookPrice(quote,true)==null);rejects(()->StockEngine.operate(portfolio,limitQuote,20000,req,null,1),409);
  var day=new LinkedHashMap<>(market);day.put("day",2L);var expired=StockEngine.operate(map(pending.get("state")),day,20000,null,null,5);check("expired".equals(map(((List<?>)map(expired.get("state")).get("orders")).get(0)).get("status")));
  rejects(()->StockEngine.operate(portfolio,market,1,req,null,1),409);var bad=request(market);bad.put("quantity",1.5);rejects(()->StockEngine.operate(portfolio,market,20000,bad,null,1),400);var budget=request(market);budget.put("budget",1L);rejects(()->StockEngine.operate(portfolio,market,20000,budget,null,1),409);
  var unsafe=request(market);unsafe.put("quantity",9007199254740992L);rejects(()->StockEngine.operate(portfolio,market,20000,unsafe,null,1),400);
  var nonfinite=request(market);nonfinite.put("quantity",Double.NaN);rejects(()->StockEngine.operate(portfolio,market,20000,nonfinite,null,1),400);
  var decimal=request(market);decimal.put("quantity",new java.math.BigDecimal("1.00000000000000000000001"));rejects(()->StockEngine.operate(portfolio,market,20000,decimal,null,1),400);
  var overflow=map(StockEngine.copy(buy.get("state")));map(map(overflow.get("holdings")).get("7203")).put("cost",StockEngine.MAX);rejects(()->StockEngine.operate(overflow,market,20000,req,null,1),400);check(n(map(map(overflow.get("holdings")).get("7203")).get("cost"))==StockEngine.MAX);
  rejects(()->StockEngine.operate(map(buy.get("state")),market,StockEngine.MAX,sell,null,1),400);
  var rolling=market;for(int i=0;i<680;i++){rolling=StockEngine.advanceMarket(rolling,106000+i*3000L);check(StockEngine.validMarket(rolling));}check(n(rolling.get("day"))>=3);check(((List<?>)map(map(rolling.get("quotes")).get("7203")).get("candles")).size()==90);
  check(StockEngine.priceLimit(999)==150&&StockEngine.priceLimit(1000)==300);System.out.println("StockEngineTest passed");
 }
}
